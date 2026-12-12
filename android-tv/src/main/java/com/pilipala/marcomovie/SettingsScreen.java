package com.pilipala.marcomovie;

import android.content.Intent;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.provider.OpenableColumns;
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
        if (a.isTvDevice()) {
            // Fast TV split-pane host: avoids creating & immediately discarding an outer
            // TvScrollView and skips full-screen HomeAmbient shader overdraw on Settings.
            a.renderDirectTvPage();
            if (HomeAmbient.effectiveBgMode(a) == Prefs.BG_MODE_WALLPAPER && a.root != null) {
                a.root.addView(
                        ImageLoader.createAtmosphere(a), 0, new FrameLayout.LayoutParams(-1, -1));
            }
            tvPage(title, note);
            return;
        }
        a.renderPage("", "");
        {
            a.body.addView(a.text(title, 28, MainActivity.WHITE));
            a.gap(a.body, 10);
        }
        if (!note.isEmpty()) {
            a.paragraph(note);
            a.gap(a.body, 6);
        }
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

    static String resolveTvCategoryId(String idOrLegacyTitle) {
        return TvSettingsRegistry.resolveCategoryId(idOrLegacyTitle);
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

    private final java.util.List<Runnable> tvCategoryRefreshers = new java.util.ArrayList<>();
    private final android.util.SparseArray<View> tvCategoryViews = new android.util.SparseArray<>();

    static int computeLeftRailViewportHeightPx(int columnsHeightPx, int footerHeightPx, int gapPx) {
        return Math.max(0, columnsHeightPx - Math.max(0, footerHeightPx) - Math.max(0, gapPx));
    }

    void tvPage(String title, String note) {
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
                a.text("Kino  " + UpdateManager.installedVersion(a), 12.5f, 0xd8f5f5f7);
        brandTitle.setTypeface(null, Typeface.BOLD);
        brandTitle.setSingleLine(true);
        brandTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        brandFoot.addView(brandTitle);
        TextView hint = a.text("↑↓ 切换分类 · → 进入内容 · 返回退出", 11f, 0x99ebebf5);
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
            TextView noteView = a.text(note, 13f, 0xa8ebebf5);
            noteView.setLineSpacing(a.dp(2), 1.12f);
            noteView.setPadding(0, a.dp(6), 0, a.dp(18));
            content.addView(noteView);
        } else {
            a.gap(content, 16);
        }
    }

    private void tvSectionHeader(String title) {
        TextView head = a.text(title, 13f, 0x99d6dff0);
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

            if (!tvDirectEntryMode && a.prefs != null) {
                a.prefs
                        .edit()
                        .putString(
                                Prefs.TV_SETTINGS_LAST_CATEGORY,
                                TvSettingsRegistry.specAt(catIndex).id)
                        .apply();
            }
            syncTvCategoryRightFocusLink(catIndex);
            for (Runnable r : tvCategoryRefreshers) r.run();
            updateTvCategoryRenderBinding(catIndex);
        }
        View targetControl = resolveTargetRightControl(catIndex);
        if (moveFocusToRight && targetControl != null) {
            targetControl.requestFocus();
        }
    }

    private void registerTvRightControl(final View control) {
        if (!a.isTvDevice() || control == null) return;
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
                        });
        tvCategoryRefreshers.add(rowSpring::refresh);
        tvCategoryViews.put(catIndex, row);
        rowSpring.refresh();
        row.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused && catIndex != tvSelectedCategory) {
                        switchTvCategoryInPlace(catIndex, false);
                    }
                    rowSpring.setFocused(focused);
                });
        row.setOnClickListener(v -> switchTvCategoryInPlace(catIndex, true));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, a.dp(50));
        size.bottomMargin = a.dp(8);
        parent.addView(row, size);
        if (catIndex == tvSelectedCategory) tvActiveCategoryButton = row;
    }

    void updatesCategory() {
        openTvCategoryById(TvSettingsRegistry.CAT_UPDATES_DIAG, null, false);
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
        link(
                "重新查看新手引导",
                "重温功能导览并重新启用首播手势提示",
                "settings-replay-onboarding",
                () -> {
                    OnboardingScreen.resetForReplay(a);
                    a.showOnboarding(true);
                });
        a.paragraph(
                "Kino "
                        + installed
                        + " · github.com/Poixtig/Kino。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。");
    }

    void link(String title, String detail, String key, Runnable action) {
        boolean tv = a.isTvDevice();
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
            caption = a.text(detail, 12.5f, 0xa8ebebf5);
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

    /** Direct entry to a TV settings category/row (Back returns to actual caller). */
    void showCategory(String categoryIdOrLegacy, String targetRowTag) {
        if (!a.isTvDevice()) {
            show();
            return;
        }
        openTvCategoryById(categoryIdOrLegacy, targetRowTag, true);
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
                "手机扫码全能配置（导航 / 多仓 / 源管理 / 核验清理 / 全部设置）",
                "同一 Wi-Fi 下手机扫码打开控制台，一站配置电视端全部板块与设置",
                "settings-qr-remote-console",
                () -> TvRemoteConfigDialog.show(a, a::refresh));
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

        Runnable buildAdvancedRows =
                () -> {
                    tvSectionHeader("高级");
                    ints(
                            "同时搜索的来源数",
                            Prefs.SEARCH_THREADS,
                            new String[] {"2 个 · 轻量", "4 个 · 均衡", "6 个 · 快速"},
                            new int[] {2, 4, 6},
                            6);
                    ints(
                            "单个来源等待时间",
                            Prefs.SEARCH_TIMEOUT,
                            new String[] {"10 秒", "20 秒", "30 秒"},
                            new int[] {10, 20, 30},
                            20);
                    toggle(
                            "内置 CPython 3.11 爬虫引擎",
                            Prefs.NATIVE_PYTHON_ENABLED,
                            true,
                            a::closeEngines);
                    toggle(
                            "异步 JS 源 WebView 兜底引擎",
                            Prefs.WEBVIEW_JS_FALLBACK,
                            true,
                            a::closeEngines);
                    toggle("启用来源扩展", Prefs.EXPERIMENTAL_CSP, true, a::closeEngines);
                    toggle("仅允许 HTTPS 插件", Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false, a::closeEngines);
                    if (!a.privateMode) {
                        link(
                                "局域网蜘蛛网关",
                                SpiderGatewayDialog.statusSummary(a),
                                "settings-spider-gateway",
                                () -> SpiderGatewayDialog.show(a));
                    }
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
                };
        boolean deferOffscreen =
                a.isTvDevice()
                        && a.ui != null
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
        // Row 1: 默认倍速（电视端按剧集连播会话保持，返回主页或切换其他剧集自动重置 1.0×）
        if (a.prefs != null && Math.abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
            a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply();
        }
        link(
                "默认倍速",
                "1.0× · 同剧连播保持，返回主页自动重置",
                "setting-play_speed",
                () -> {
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
        toggle("自动播放下一集", Prefs.AUTO_NEXT, true, null);
        toggle("常显片名艺术字", "点播时在画面角落显示本片已有的艺术字", Prefs.TV_PLAYBACK_TITLE_LOGO_ENABLED, false, null);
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
        int skipRecordCount = PlaybackControls.countVideoSkipRecords(a);
        int v2MarkerCount = VideoMarkerRepository.count(a);
        String skipSummary =
                (skipRecordCount <= 0 && v2MarkerCount <= 0)
                        ? "管理按剧跳过规则与按集打点记录"
                        : ("本剧规则 "
                                + skipRecordCount
                                + " 条 · 本集打点 "
                                + (v2MarkerCount < 0 ? "读取异常" : v2MarkerCount + " 条")
                                + " · 点击查看或清空");
        link(
                "片头片尾管理",
                skipSummary,
                "setting-" + Prefs.VIDEO_SKIP_RECORDS,
                () -> PlaybackControls.showVideoSkipRecordsDialog(a, a::refresh));
        link(
                "跳过片头片尾 3 秒可取消倒计时",
                PlayerHudPrefs.isSkipCountdownEnabled(a) ? "开启（3 秒倒计时）" : "关闭（立即跳过）",
                "setting-" + PlayerHudPrefs.KEY_SKIP_COUNTDOWN,
                () -> {
                    PlayerHudPrefs.setSkipCountdownEnabled(
                            a, !PlayerHudPrefs.isSkipCountdownEnabled(a));
                    a.refresh();
                });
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
        toggle("HLS 点播广告分段启发式过滤", Prefs.HLS_AD_STRIP, false, null);
        ints(
                "直链本地分块缓存",
                Prefs.MEDIA_CACHE_MB,
                new String[] {"关闭", "128 MB", "256 MB（默认）", "512 MB", "1024 MB"},
                new int[] {0, 128, 256, 512, 1024},
                256);
        ints(
                "网络缓冲",
                Prefs.BUFFER_SECONDS,
                new String[] {"15 秒 · 节省内存", "30 秒 · 均衡", "50 秒 · 网络波动"},
                new int[] {15, 30, 50},
                30);
        toggle("优先使用兼容音频解码", Prefs.SOFTWARE_AUDIO, false, null);
        toggle("优先选择 AAC 音轨", Prefs.PREFER_AAC, false, null);
        link("解码组件", "查看本机已加载的音频与视频扩展", "settings-decoders", () -> open(this::decoders));
        a.paragraph(
                "兼容音频解码仅切换音频，不强制视频软解码；AAC 优先仅在媒体包含可用 AAC 音轨时生效。以上两项用于 Media3。系统播放器支持的字幕与网络格式少于"
                        + " Media3。");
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
                new String[] {"智能默认（自动避开解说音轨）", "优先中文 / 国语", "优先原声 / 片源默认"},
                new int[] {0, 1, 2},
                0);

        tvSectionHeader("弹幕外观与过滤");
        link(
                "弹幕显示区域与密度",
                "区域 "
                        + Math.round(dmCfg.displayArea * 100f)
                        + "% · 同屏上限 "
                        + dmCfg.maxRows
                        + " 行（进入弹幕面板调节）",
                "setting-danmu-display",
                this::openDanmuPanelFromSettings);
        link(
                "弹幕字号、透明度与时间偏移",
                "字号 "
                        + Math.round(dmCfg.fontSizeSp)
                        + " · 透明度 "
                        + Math.round(dmCfg.opacity * 100f)
                        + "% · 偏移 "
                        + String.format(
                                java.util.Locale.ROOT, "%+.1fs", dmCfg.timeOffsetMs / 1000f),
                "setting-danmu-style",
                this::openDanmuPanelFromSettings);
        int ruleCount = dmCfg.blockRules != null ? dmCfg.blockRules.size() : 0;
        link(
                "弹幕屏蔽词与过滤规则",
                (ruleCount == 0 ? "未设屏蔽规则" : ("已设 " + ruleCount + " 条屏蔽规则")) + " · 滚动/顶部/底部弹幕开关",
                "setting-danmu-filter",
                this::openDanmuPanelFromSettings);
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
        link("TMDB 高清横版海报", "配置海报来源与致谢", "setting-tmdb-artwork", this::tmdbArtworkDialog);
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
        link(
                "首页壁纸与柔光主题",
                HomeAmbient.activeBackgroundSummary(a),
                "settings-wallpaper",
                () -> open(this::wallpaper));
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
        toggle("遥控焦点轻触音效", Prefs.TV_FOCUS_SOUND, true, null);
        toggle(
                "减少透明效果",
                Prefs.REDUCED_TRANSPARENCY,
                false,
                () -> com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root));
        toggle("开屏动画", Prefs.STARTUP_ANIMATION, true, null);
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
        if (!a.isTvDevice()) {
            MobileShell.showDrawerPicker(a, title, subtitle, labels, -1, handleChoice::accept);
        } else {
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setItems(labels, (d, which) -> handleChoice.accept(which))
                    .setNegativeButton("关闭", null)
                    .show();
        }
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
        toggle("遥控焦点轻触音效", Prefs.TV_FOCUS_SOUND, true, null);
        if (!a.isTvDevice()) {
            toggle("首页推荐卡片", Prefs.SHOW_HERO_BANNER, true, null);
            toggle("海报配色柔光", Prefs.HOME_AMBIENT, true, null);
        }
        toggle(
                "减少透明效果",
                Prefs.REDUCED_TRANSPARENCY,
                false,
                () -> com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root));
        toggle("开屏动画", Prefs.STARTUP_ANIMATION, true, null);
        toggle(
                "减少动态效果",
                Prefs.REDUCED,
                false,
                () -> a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false));
    }

    private void applyTvBackgroundMode(int mode) {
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

    private Button makeStudioPill(String label, String tag, boolean active, Runnable onClick) {
        final Button b = a.button(label, tag, onClick);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(13.5f);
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
        boolean reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        LinearLayout card = a.vertical();
        card.setTag(TvHomeSections.SETTINGS_GROUP_TAG);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(16));
        card.setBackground(
                TvV17Surface.rounded(
                        reducedTrans ? 0xee1c212b : 0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

        LinearLayout head = a.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = a.text("首页展示板块", 15.5f, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        head.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView countBadge = a.text(TvHomeSections.summaryLabel(a), 11.5f, 0xd8d8e6ff);
        countBadge.setTypeface(null, Typeface.BOLD);
        countBadge.setSingleLine(true);
        countBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        countBadge.setBackground(TvV17Surface.rounded(0x24ffffff, a.dp(999), 0x30ffffff, a.dp(1)));
        head.addView(countBadge, new LinearLayout.LayoutParams(-2, -2));
        card.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView subView =
                a.text("自由控制首页各板块的显示与收起（关闭「近期热剧」并保留「未完待续」时，未完待续将自动铺满整行）", 12f, 0xa6ebebf5);
        subView.setPadding(0, a.dp(5), 0, a.dp(14));
        card.addView(subView, new LinearLayout.LayoutParams(-1, -2));

        java.util.List<TvHomeSections.SectionSpec> specs = TvHomeSections.ALL_SPECS;
        int cols = 2;
        int totalRows = (specs.size() + cols - 1) / cols;
        final int idleStrokePx = Math.max(1, a.dp(1));
        for (int r = 0; r < totalRows; r++) {
            LinearLayout row = a.row();
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout prevCapsule = null;
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx >= specs.size()) {
                    LinearLayout.LayoutParams blankLp = new LinearLayout.LayoutParams(0, 1, 1f);
                    if (c > 0) blankLp.leftMargin = a.dp(12);
                    row.addView(new View(a), blankLp);
                    continue;
                }
                final TvHomeSections.SectionSpec spec = specs.get(idx);
                final boolean[] enabled = {TvHomeSections.isVisible(a, spec.id)};

                final LinearLayout capsule = a.row();
                capsule.setTag(TvHomeSections.TOGGLE_TAG_PREFIX + spec.id);
                capsule.setId(View.generateViewId());
                capsule.setGravity(Gravity.CENTER_VERTICAL);
                capsule.setPadding(a.dp(18), a.dp(10), a.dp(12), a.dp(10));
                capsule.setFocusable(true);
                capsule.setFocusableInTouchMode(true);
                capsule.setClickable(true);
                capsule.setContentDescription(spec.title + "，" + (enabled[0] ? "已开启" : "已关闭"));

                final TextView nameTv =
                        a.text(spec.title, 14f, enabled[0] ? MainActivity.WHITE : 0x99d0d6e4);
                nameTv.setTypeface(null, Typeface.BOLD);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                capsule.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

                final MobileShell.IosSwitchView capsuleSwitch =
                        new MobileShell.IosSwitchView(a, enabled[0]);
                LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(a.dp(44), a.dp(26));
                swLp.leftMargin = a.dp(10);
                capsule.addView(capsuleSwitch, swLp);

                final android.graphics.drawable.GradientDrawable capBg =
                        TvV17Surface.rounded(
                                enabled[0] ? 0x2a80c2ff : 0x16ffffff,
                                a.dp(999),
                                enabled[0] ? 0x5880c2ff : 0x22ffffff,
                                idleStrokePx);
                capsule.setBackground(capBg);

                final FocusMotion.SpringHandle capSpring =
                        FocusMotion.bindCustomSpring(
                                a,
                                capsule,
                                1.032f,
                                p -> {
                                    int baseFill = enabled[0] ? 0x2a80c2ff : 0x16ffffff;
                                    int baseStroke = enabled[0] ? 0x5880c2ff : 0x22ffffff;
                                    int baseText = enabled[0] ? MainActivity.WHITE : 0x99d0d6e4;
                                    capBg.setColor(FocusMotion.lerpColor(baseFill, 0xfff5f5f7, p));
                                    capBg.setStroke(
                                            idleStrokePx,
                                            FocusMotion.lerpColor(baseStroke, 0xffffffff, p));
                                    nameTv.setTextColor(
                                            FocusMotion.lerpColor(baseText, 0xff101013, p));
                                });
                capsule.setOnFocusChangeListener((v, f) -> capSpring.setFocused(f));
                a.pressFeedback(capsule);
                capsule.setOnClickListener(
                        v -> {
                            boolean next = !enabled[0];
                            if (!TvHomeSections.setVisible(a, spec.id, next)) {
                                a.toast("至少保留 1 个首页展示板块");
                                return;
                            }
                            enabled[0] = next;
                            capsuleSwitch.setChecked(next, !a.reduced);
                            capsule.setContentDescription(
                                    spec.title + "，" + (next ? "已开启" : "已关闭"));
                            capSpring.refresh();
                            countBadge.setText(TvHomeSections.summaryLabel(a));
                        });

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, a.dp(46), 1f);
                if (c > 0) cLp.leftMargin = a.dp(12);
                row.addView(capsule, cLp);
                if (c == 0) {
                    registerTvRightControl(capsule);
                } else if (prevCapsule != null) {
                    prevCapsule.setNextFocusRightId(capsule.getId());
                    capsule.setNextFocusLeftId(prevCapsule.getId());
                }
                prevCapsule = capsule;
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (r + 1 < totalRows) rowLp.bottomMargin = a.dp(10);
            card.addView(row, rowLp);
        }

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.bottomMargin = a.dp(18);
        a.body.addView(card, cardLp);
    }

    private void addTvBackgroundStudioInline(boolean compact) {
        final int mode = HomeAmbient.effectiveBgMode(a);
        final int currentPreset = Prefs.clampGlowPreset(a.prefs.getInt(Prefs.TV_GLOW_PRESET, 0));
        final int currentStrength = a.prefs.getInt(Prefs.TV_AMBIENT_PERCENT, 75);

        // Card 1: Background Mode Selector + Strength Controls
        LinearLayout studioCard = a.vertical();
        studioCard.setClipChildren(false);
        studioCard.setClipToPadding(false);
        studioCard.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(16));
        studioCard.setBackground(TvV17Surface.rounded(0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

        TextView modeHeader = a.text("背景渲染模式", 15, MainActivity.WHITE);
        modeHeader.setTypeface(null, Typeface.BOLD);
        studioCard.addView(modeHeader);
        TextView modeSub = a.text("选择封面自适应柔光、自定义柔光渐变或手机扫码上传壁纸，切换即时生效", 12, 0xa6ebebf5);
        modeSub.setPadding(0, a.dp(4), 0, a.dp(12));
        studioCard.addView(modeSub);

        LinearLayout modeRow = a.row();
        modeRow.setClipChildren(false);
        modeRow.setClipToPadding(false);
        String[] modeLabels = {"封面自适应柔光", "自定义柔光渐变", "图片壁纸", "纯深色"};
        int[] modeValues = {
            Prefs.BG_MODE_ADAPTIVE,
            Prefs.BG_MODE_GRADIENT,
            Prefs.BG_MODE_WALLPAPER,
            Prefs.BG_MODE_DARK
        };
        for (int i = 0; i < modeLabels.length; i++) {
            final int targetMode = modeValues[i];
            Button pill =
                    makeStudioPill(
                            modeLabels[i],
                            "tv-bg-mode:" + targetMode,
                            mode == targetMode,
                            () -> {
                                if (targetMode == Prefs.BG_MODE_WALLPAPER
                                        && !new File(a.getFilesDir(), "wallpaper.jpg").exists()) {
                                    new WallpaperUploadDialog(a, a::refresh).show();
                                    return;
                                }
                                applyTvBackgroundMode(targetMode);
                            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(40));
            if (i > 0) lp.leftMargin = a.dp(10);
            modeRow.addView(pill, lp);
            if (i == 0) registerTvRightControl(pill);
        }
        studioCard.addView(modeRow, new LinearLayout.LayoutParams(-1, -2));

        // Strength pills when glow is active
        if (mode == Prefs.BG_MODE_ADAPTIVE || mode == Prefs.BG_MODE_GRADIENT) {
            a.gap(studioCard, 14);
            LinearLayout strengthRow = a.row();
            strengthRow.setClipChildren(false);
            strengthRow.setClipToPadding(false);
            TextView sLabel = a.text("柔光浓度", 13.5f, 0xc8ebebf5);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.rightMargin = a.dp(14);
            strengthRow.addView(sLabel, slp);
            String[] sLabels = {"柔和微光", "标准柔光", "浓郁流光"};
            int[] sVals = {35, 75, 100};
            int activeIdx = currentStrength <= 50 ? 0 : (currentStrength <= 85 ? 1 : 2);
            for (int i = 0; i < sLabels.length; i++) {
                final int val = sVals[i];
                Button sb =
                        makeStudioPill(
                                sLabels[i],
                                "tv-glow-strength:" + val,
                                activeIdx == i,
                                () -> {
                                    a.prefs.edit().putInt(Prefs.TV_AMBIENT_PERCENT, val).apply();
                                    if (a.homeAmbient != null) {
                                        a.homeAmbient.setStrength(Prefs.tvAmbientStrength(val));
                                    }
                                    a.refresh();
                                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(36));
                if (i > 0) lp.leftMargin = a.dp(8);
                strengthRow.addView(sb, lp);
                if (i == 0) registerTvRightControl(sb);
            }
            studioCard.addView(strengthRow, new LinearLayout.LayoutParams(-1, -2));
        }

        LinearLayout.LayoutParams studioLp = new LinearLayout.LayoutParams(-1, -2);
        studioLp.bottomMargin = a.dp(20);
        a.body.addView(studioCard, studioLp);

        // Card 2: Apple TV Soft Glow Preset Grid (2x3) + Custom Color Tuner
        if (!compact || mode == Prefs.BG_MODE_GRADIENT) {
            LinearLayout themeCard = a.vertical();
            themeCard.setClipChildren(false);
            themeCard.setClipToPadding(false);
            themeCard.setPadding(a.dp(22), a.dp(20), a.dp(22), a.dp(20));
            themeCard.setBackground(
                    TvV17Surface.rounded(0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

            LinearLayout themeHead = a.row();
            themeHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView themeTitle = a.text("客厅全局渐变柔光主题", 15.5f, MainActivity.WHITE);
            themeTitle.setTypeface(null, Typeface.BOLD);
            themeHead.addView(themeTitle, new LinearLayout.LayoutParams(0, -2, 1f));
            Button customBtn =
                    makeStudioPill(
                            "自定义颜色调节",
                            "tv-glow-custom-tuner",
                            mode == Prefs.BG_MODE_GRADIENT
                                    && currentPreset == HomeAmbient.PRESET_CUSTOM,
                            this::showCustomGlowTunerDialog);
            themeHead.addView(customBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
            themeCard.addView(themeHead, new LinearLayout.LayoutParams(-1, -2));
            a.gap(themeCard, 16);

            for (int r = 0; r < 2; r++) {
                LinearLayout gridRow = a.row();
                gridRow.setClipChildren(false);
                gridRow.setClipToPadding(false);
                for (int c = 0; c < 3; c++) {
                    final int idx = r * 3 + c;
                    final boolean isSelected =
                            mode == Prefs.BG_MODE_GRADIENT && currentPreset == idx;
                    LinearLayout swatch =
                            buildGlowPresetCard(
                                    idx,
                                    HomeAmbient.PRESET_NAMES[idx],
                                    HomeAmbient.PRESET_SUBTITLES[idx],
                                    HomeAmbient.PRESET_LEFT[idx],
                                    HomeAmbient.PRESET_RIGHT[idx],
                                    isSelected);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                    if (c < 2) lp.rightMargin = a.dp(14);
                    gridRow.addView(swatch, lp);
                    if (c == 0) registerTvRightControl(swatch);
                }
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (r == 0) rowLp.bottomMargin = a.dp(14);
                themeCard.addView(gridRow, rowLp);
            }

            LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(-1, -2);
            themeLp.bottomMargin = a.dp(20);
            a.body.addView(themeCard, themeLp);
        }
    }

    private LinearLayout buildGlowPresetCard(
            final int index,
            String name,
            String subtitle,
            final int leftColor,
            final int rightColor,
            final boolean selected) {
        final LinearLayout card = a.vertical();
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
        card.setTag("tv-glow-preset:" + index);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setClickable(true);
        a.pressFeedback(card);

        // Two-tone gradient preview bar
        FrameLayout previewBox = new FrameLayout(a);
        android.graphics.drawable.GradientDrawable grad =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {leftColor, rightColor});
        grad.setCornerRadius(a.dp(10));
        previewBox.setBackground(grad);
        if (selected) {
            TextView badge = a.text("✓ 当前", 10.5f, MainActivity.WHITE);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            badge.setBackground(a.bg(0xbb101318, 10));
            FrameLayout.LayoutParams blp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            blp.topMargin = a.dp(6);
            blp.rightMargin = a.dp(6);
            previewBox.addView(badge, blp);
        }
        card.addView(previewBox, new LinearLayout.LayoutParams(-1, a.dp(50)));
        a.gap(card, 9);

        LinearLayout titleRow = a.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot1 = new View(a);
        dot1.setBackground(a.bg(leftColor, 6));
        LinearLayout.LayoutParams d1 = new LinearLayout.LayoutParams(a.dp(9), a.dp(9));
        d1.rightMargin = a.dp(5);
        titleRow.addView(dot1, d1);
        View dot2 = new View(a);
        dot2.setBackground(a.bg(rightColor, 6));
        LinearLayout.LayoutParams d2 = new LinearLayout.LayoutParams(a.dp(9), a.dp(9));
        d2.rightMargin = a.dp(8);
        titleRow.addView(dot2, d2);
        final TextView titleView = a.text(name, 14, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleRow.addView(titleView);
        card.addView(titleRow);

        final TextView subView = a.text(subtitle, 11, 0xa8ebebf5);
        subView.setSingleLine(true);
        subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subView.setPadding(0, a.dp(3), 0, 0);
        card.addView(subView);

        final int restBg = selected ? 0x36ffffff : 0x5512161f;
        final int restStroke = selected ? 0x9980c2ff : 0x22ffffff;
        final int idleStrokePx = Math.max(1, a.dp(1));
        final int focusStrokePx = Math.max(2, a.dp(2));
        final android.graphics.drawable.GradientDrawable cardBg =
                TvV17Surface.rounded(restBg, a.dp(14), restStroke, idleStrokePx);
        card.setBackground(cardBg);
        final FocusMotion.SpringHandle cardSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        card,
                        1.032f,
                        p -> {
                            cardBg.setColor(FocusMotion.lerpColor(restBg, 0xfff5f5f7, p));
                            cardBg.setStroke(
                                    p > 0.5f ? focusStrokePx : idleStrokePx,
                                    FocusMotion.lerpColor(restStroke, 0xffffffff, p));
                            titleView.setTextColor(
                                    FocusMotion.lerpColor(MainActivity.WHITE, 0xff101013, p));
                            subView.setTextColor(FocusMotion.lerpColor(0xa8ebebf5, 0xff48484a, p));
                        });
        card.setOnFocusChangeListener(
                (v, focused) -> {
                    cardSpring.setFocused(focused);
                    if (focused && a.homeAmbient != null) {
                        a.homeAmbient.previewCustomColors(leftColor, rightColor);
                    }
                });
        card.setOnClickListener(
                v -> {
                    a.prefs
                            .edit()
                            .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                            .putInt(Prefs.TV_GLOW_PRESET, index)
                            .putBoolean(Prefs.WALLPAPER_ENABLED, false)
                            .putBoolean(Prefs.HOME_AMBIENT, true)
                            .apply();
                    a.refresh();
                });
        return card;
    }

    private void showCustomGlowTunerDialog() {
        int[] active = HomeAmbient.activeGradientColors(a);
        final float[] leftHsv = new float[3];
        final float[] rightHsv = new float[3];
        Color.colorToHSV(active[0], leftHsv);
        Color.colorToHSV(active[1], rightHsv);
        if (leftHsv[1] < 0.15f) leftHsv[1] = 0.55f;
        if (leftHsv[2] < 0.25f) leftHsv[2] = 0.48f;
        if (rightHsv[1] < 0.15f) rightHsv[1] = 0.55f;
        if (rightHsv[2] < 0.25f) rightHsv[2] = 0.48f;

        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        final View previewBar = new View(a);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, a.dp(64));
        pLp.bottomMargin = a.dp(14);
        panel.addView(previewBar, pLp);

        final TextView leftHueVal = a.text("", 13, 0xd8ebebf5);
        final TextView leftSatVal = a.text("", 13, 0xd8ebebf5);
        final TextView rightHueVal = a.text("", 13, 0xd8ebebf5);
        final TextView rightSatVal = a.text("", 13, 0xd8ebebf5);

        Runnable syncPreview =
                () -> {
                    int lc = Color.HSVToColor(leftHsv);
                    int rc = Color.HSVToColor(rightHsv);
                    android.graphics.drawable.GradientDrawable gd =
                            new android.graphics.drawable.GradientDrawable(
                                    android.graphics.drawable.GradientDrawable.Orientation
                                            .LEFT_RIGHT,
                                    new int[] {lc, rc});
                    gd.setCornerRadius(a.dp(14));
                    gd.setStroke(a.dp(1), 0x44ffffff);
                    previewBar.setBackground(gd);
                    leftHueVal.setText(Math.round(leftHsv[0]) + "°");
                    leftSatVal.setText(Math.round(leftHsv[1] * 100) + "%");
                    rightHueVal.setText(Math.round(rightHsv[0]) + "°");
                    rightSatVal.setText(Math.round(rightHsv[1] * 100) + "%");
                    if (a.homeAmbient != null) {
                        a.homeAmbient.previewCustomColors(lc, rc);
                    }
                };

        addColorAdjustRow(
                panel,
                "左上主光 · 色相",
                leftHueVal,
                () -> {
                    leftHsv[0] = (leftHsv[0] + 345f) % 360f;
                    syncPreview.run();
                },
                () -> {
                    leftHsv[0] = (leftHsv[0] + 15f) % 360f;
                    syncPreview.run();
                });
        addColorAdjustRow(
                panel,
                "左上主光 · 饱和度",
                leftSatVal,
                () -> {
                    leftHsv[1] = Math.max(0.15f, leftHsv[1] - 0.1f);
                    syncPreview.run();
                },
                () -> {
                    leftHsv[1] = Math.min(0.85f, leftHsv[1] + 0.1f);
                    syncPreview.run();
                });
        addColorAdjustRow(
                panel,
                "右下辅光 · 色相",
                rightHueVal,
                () -> {
                    rightHsv[0] = (rightHsv[0] + 345f) % 360f;
                    syncPreview.run();
                },
                () -> {
                    rightHsv[0] = (rightHsv[0] + 15f) % 360f;
                    syncPreview.run();
                });
        addColorAdjustRow(
                panel,
                "右下辅光 · 饱和度",
                rightSatVal,
                () -> {
                    rightHsv[1] = Math.max(0.15f, rightHsv[1] - 0.1f);
                    syncPreview.run();
                },
                () -> {
                    rightHsv[1] = Math.min(0.85f, rightHsv[1] + 0.1f);
                    syncPreview.run();
                });

        syncPreview.run();

        new AppDialog.Builder(a)
                .setTitle("自定义柔光双色")
                .setView(panel)
                .setNegativeButton(
                        "取消",
                        (d, w) -> {
                            if (a.homeAmbient != null) a.homeAmbient.applyFromPrefs(true);
                        })
                .setPositiveButton(
                        "应用此柔光配色",
                        (d, w) -> {
                            int lc = Color.HSVToColor(leftHsv) & 0xFFFFFF;
                            int rc = Color.HSVToColor(rightHsv) & 0xFFFFFF;
                            a.prefs
                                    .edit()
                                    .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                                    .putInt(Prefs.TV_GLOW_PRESET, HomeAmbient.PRESET_CUSTOM)
                                    .putInt(Prefs.TV_GLOW_COLOR_LEFT, lc)
                                    .putInt(Prefs.TV_GLOW_COLOR_RIGHT, rc)
                                    .putBoolean(Prefs.WALLPAPER_ENABLED, false)
                                    .putBoolean(Prefs.HOME_AMBIENT, true)
                                    .apply();
                            a.refresh();
                            a.toast("自定义柔光配色已保存");
                        })
                .show();
    }

    private void addColorAdjustRow(
            LinearLayout parent,
            String label,
            TextView valueText,
            Runnable onMinus,
            Runnable onPlus) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(4), 0, a.dp(4));
        TextView lbl = a.text(label, 14, MainActivity.WHITE);
        row.addView(lbl, new LinearLayout.LayoutParams(0, -2, 1f));
        Button minus = a.navButton("－", "tuner-minus-" + label, onMinus);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(a.dp(46), a.dp(36));
        row.addView(minus, ml);
        valueText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(a.dp(62), -2);
        row.addView(valueText, vl);
        Button plus = a.navButton("＋", "tuner-plus-" + label, onPlus);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(a.dp(46), a.dp(36));
        row.addView(plus, pl);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    void wallpaper() {
        page("首页壁纸", "支持手机扫码上传本地高清图片、Apple TV 柔光渐变主题、自定义双色调节与剧集封面色调自适应。");
        if (a.isTvDevice()) {
            addTvBackgroundStudioInline(false);
            link(
                    "手机扫码上传替换壁纸",
                    "同一 Wi-Fi 下手机扫码，直接从相册选图传到电视",
                    "wallpaper-qr-upload",
                    () -> new WallpaperUploadDialog(a, a::refresh).show());
        }
        link("选择本地图片", "JPG、PNG、WebP", "wallpaper-file", () -> pick(44, "image/*", false));
        link("从图片地址导入", "输入你自己的 HTTP / HTTPS 图片地址", "wallpaper-url", this::wallpaperUrl);
        ints(
                "壁纸压暗",
                Prefs.WALLPAPER_DIM,
                new String[] {"轻 · 40%", "适中 · 60%", "深 · 80%"},
                new int[] {40, 60, 80},
                60);
        link(
                "切换为封面自适应柔光",
                "跟随首页选中的剧集封面主色调自动渲染柔光背景",
                "wallpaper-reset",
                () -> applyTvBackgroundMode(Prefs.BG_MODE_ADAPTIVE));
        if (new File(a.getFilesDir(), "wallpaper.jpg").exists())
            link(
                    "启用已保存的图片壁纸",
                    "使用上次上传或导入的图片",
                    "wallpaper-enable",
                    () -> applyTvBackgroundMode(Prefs.BG_MODE_WALLPAPER));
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
        toggle("HLS 点播广告分段启发式过滤", Prefs.HLS_AD_STRIP, false, null);
        ints(
                "直链本地分块缓存",
                Prefs.MEDIA_CACHE_MB,
                new String[] {"关闭", "128 MB", "256 MB（默认）", "512 MB", "1024 MB"},
                new int[] {0, 128, 256, 512, 1024},
                256);
        ints(
                "人声与响度增益",
                Prefs.LOUDNESS_BOOST,
                new String[] {"关闭", "+4 dB", "+8 dB", "+12 dB"},
                new int[] {0, 4, 8, 12},
                0);
        toggle("内置 CPython 3.11 爬虫引擎", Prefs.NATIVE_PYTHON_ENABLED, true, a::closeEngines);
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
                new String[] {"15 秒 · 节省内存", "30 秒 · 均衡", "50 秒 · 网络波动"},
                new int[] {15, 30, 50},
                30);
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
        toggle("自动播放下一集", Prefs.AUTO_NEXT, true, null);
        if (a.isTvDevice()) {
            toggle("播放中右上角显示进度与时间", Prefs.TV_PLAYER_TOP_RIGHT_HUD, true, null);
        } else {
            toggle("播放页常显时间", Prefs.PLAYER_ALWAYS_SHOW_CLOCK, false, null);
        }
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
                "跳过片头片尾 3 秒可取消倒计时",
                PlayerHudPrefs.isSkipCountdownEnabled(a) ? "开启（3 秒倒计时）" : "关闭（立即跳过）",
                "setting-" + PlayerHudPrefs.KEY_SKIP_COUNTDOWN,
                () -> {
                    PlayerHudPrefs.setSkipCountdownEnabled(
                            a, !PlayerHudPrefs.isSkipCountdownEnabled(a));
                    a.refresh();
                });
        
        ints("循环", Prefs.REPEAT_MODE, new String[] {"关闭", "单集循环", "列表循环"}, new int[] {0, 1, 2}, 0);
        int skipRecordCount = PlaybackControls.countVideoSkipRecords(a);
        link(
                "片头片尾独立记录",
                skipRecordCount <= 0
                        ? "每部影片在播放页独立保存片头片尾，不全局同步"
                        : "已独立记录 " + skipRecordCount + " 部影片 · 点击查看或清空",
                "setting-" + Prefs.VIDEO_SKIP_RECORDS,
                () -> PlaybackControls.showVideoSkipRecordsDialog(a, a::refresh));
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
                new String[] {"智能默认（自动避开解说音轨）", "优先中文 / 国语", "优先原声 / 片源默认"},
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
                "兼容音频解码仅切换音频，不强制视频软解码；AAC 优先仅在媒体包含可用 AAC 音轨时生效，不会转换文件。以上两项用于"
                        + " Media3。音效取决于电视提供的音频接口。系统播放器支持的字幕和网络格式少于 Media3；播放器中的字幕按钮可导入外部字幕。");
    }

    void showTvToolbarOrderDialog() {
        new AppDialog.Builder(a)
                .setTitle("播放工具栏排列")
                .setItems(
                        new String[] {"点播工具栏", "直播工具栏"},
                        (d, which) ->
                                showTvToolbarOrderDialogInternal(false, which == 1, null, null))
                .show();
    }

    void showTvToolbarOrderDialogForPlayer(Runnable onApplied, Runnable onBackToMore) {
        showTvToolbarOrderDialogInternal(true, a.isLive(), onApplied, onBackToMore);
    }

    private void showTvToolbarOrderDialogInternal(
            final boolean fromPlayer,
            final boolean live,
            final Runnable onApplied,
            final Runnable onBackToMore) {
        final boolean modernStyle = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0;
        final boolean reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        final String orderKey = live ? Prefs.TV_LIVE_TOOLBAR_ORDER : Prefs.TV_PLAYER_TOOLBAR_ORDER;
        final String initialSaved = TvPlayerToolbarOrder.saved(a.prefs, live);
        final java.util.List<String> order =
                TvPlayerToolbarOrder.resolveOrder(initialSaved, modernStyle, live);
        if (order.isEmpty()) return;

        final View returnFocus = a.getCurrentFocus();
        final String[] grabbedKey = {null};
        final int[] focusedSlot = {0};
        final boolean[] changed = {false};

        final android.app.Dialog dialog = new TvRemoteDialog(a);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout panel = a.vertical();
        panel.setTag("tv-toolbar-order-dialog");
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        panel.setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(18));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(24), TvGlassTier.currentTier(a)));

        LinearLayout titleRow = a.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = a.text("播放工具条按钮排列", 20, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        titleRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView stylePill = a.text(modernStyle ? "极简无框影院" : "专业双层无大框仪表面板", 11.5f, 0xd8d8e6ff);
        stylePill.setTypeface(null, Typeface.BOLD);
        stylePill.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        stylePill.setBackground(TvV17Surface.rounded(0x28ffffff, a.dp(999), 0x38ffffff, a.dp(1)));
        titleRow.addView(stylePill, new LinearLayout.LayoutParams(-2, -2));
        panel.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = a.text("◀ ▶ 直接左移/右移 · 确认键抓起调序 · 下方可增减按钮或恢复默认", 12.5f, 0xb2ebebf5);
        subtitle.setPadding(0, a.dp(5), 0, a.dp(12));
        panel.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout previewBox = a.vertical();
        previewBox.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(10));
        previewBox.setBackground(TvV17Surface.rounded(0x7a0d1118, a.dp(14), 0x22ffffff, a.dp(1)));
        TextView previewHeading = a.text("实时预览（从左到右）", 11f, 0x99ebebf5);
        previewHeading.setPadding(a.dp(2), 0, 0, a.dp(7));
        previewBox.addView(previewHeading);

        final HorizontalScrollView previewScroller = new HorizontalScrollView(a);
        previewScroller.setHorizontalScrollBarEnabled(false);
        previewScroller.setFocusable(false);
        previewScroller.setFillViewport(true);
        final LinearLayout previewStrip = a.row();
        previewStrip.setTag("tv-toolbar-order-preview");
        previewStrip.setGravity(Gravity.CENTER_VERTICAL);
        previewScroller.addView(previewStrip, new FrameLayout.LayoutParams(-2, -2));
        previewBox.addView(previewScroller, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams prevBoxLp = new LinearLayout.LayoutParams(-1, -2);
        prevBoxLp.bottomMargin = a.dp(12);
        panel.addView(previewBox, prevBoxLp);

        final LinearLayout listContainer = a.vertical();
        listContainer.setClipChildren(false);
        listContainer.setClipToPadding(false);
        listContainer.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final java.util.List<LinearLayout> rowViews = new java.util.ArrayList<>();
        final java.util.List<TextView> indexBadges = new java.util.ArrayList<>();
        final java.util.List<TextView> nameViews = new java.util.ArrayList<>();
        final java.util.List<TextView> hintViews = new java.util.ArrayList<>();
        final java.util.List<TextView> previewChips = new java.util.ArrayList<>();

        final Runnable persistOrder =
                () -> {
                    String existing = TvPlayerToolbarOrder.saved(a.prefs, live);
                    String merged =
                            TvPlayerToolbarOrder.mergeEditedOrder(existing, order, modernStyle);
                    android.content.SharedPreferences.Editor edit = a.prefs.edit();
                    if (!live && !a.prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER))
                        edit.putString(Prefs.TV_LIVE_TOOLBAR_ORDER, existing);
                    edit.putString(orderKey, merged).apply();
                    changed[0] = true;
                };

        final Button[] footerBtnRefs = new Button[3];

        final Runnable syncAll =
                () -> {
                    int n = order.size();
                    int focusedRowIdx = -1;
                    for (int i = 0; i < n && i < rowViews.size(); i++) {
                        String key = order.get(i);
                        boolean grabbed = key.equals(grabbedKey[0]);
                        LinearLayout rowView = rowViews.get(i);
                        TextView badgeView = indexBadges.get(i);
                        TextView nameView = nameViews.get(i);
                        TextView hintView = hintViews.get(i);
                        TextView chipView = previewChips.get(i);
                        boolean focused = rowView.hasFocus();
                        if (focused) focusedRowIdx = i;

                        rowView.setTag("toolbar-order-row:" + key);
                        badgeView.setText(String.valueOf(i + 1));
                        nameView.setText(TvPlayerToolbarOrder.settingsLabel(key));

                        String hintText;
                        if (grabbed) {
                            hintText = "● 移动中 · ▲▼◀▶ 调序 · 确认放下";
                        } else if (focused) {
                            if (i == 0) {
                                hintText = "确认抓起 · 右移 ▶";
                            } else if (i == n - 1) {
                                hintText = "◀ 左移 · 确认抓起";
                            } else {
                                hintText = "◀ 左移 · 确认抓起 · 右移 ▶";
                            }
                        } else {
                            hintText =
                                    (i > 0 ? "◀ " : "   ")
                                            + "第 "
                                            + (i + 1)
                                            + " 位"
                                            + (i < n - 1 ? " ▶" : "   ");
                        }
                        hintView.setText(hintText);

                        int nextRowState = grabbed ? 2 : (focused ? 1 : 0);
                        if (nextRowState == 2) {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            0xff0a84ff, a.dp(13), 0x9980c2ff, a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x38ffffff, a.dp(999), 0, 0));
                            badgeView.setTextColor(MainActivity.WHITE);
                            nameView.setTextColor(MainActivity.WHITE);
                            hintView.setTextColor(0xeef5f7fb);
                        } else if (nextRowState == 1) {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            0xfff5f5f7, a.dp(13), 0xffffffff, a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x1f101013, a.dp(999), 0, 0));
                            badgeView.setTextColor(0xff101013);
                            nameView.setTextColor(0xff101013);
                            hintView.setTextColor(0xff48484a);
                        } else {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            reducedTrans ? 0xee202632 : 0x8a202632,
                                            a.dp(13),
                                            0x20ffffff,
                                            a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x24ffffff, a.dp(999), 0, 0));
                            badgeView.setTextColor(0xdcebebf5);
                            nameView.setTextColor(MainActivity.WHITE);
                            hintView.setTextColor(0x99ebebf5);
                        }

                        chipView.setText((i + 1) + " " + TvPlayerToolbarOrder.shortChipLabel(key));
                        if (nextRowState == 2) {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0xff0a84ff, a.dp(999), 0x9980c2ff, a.dp(1)));
                            chipView.setTextColor(MainActivity.WHITE);
                            chipView.setTypeface(null, Typeface.BOLD);
                        } else if (nextRowState == 1) {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0xfff5f5f7, a.dp(999), 0xffffffff, a.dp(1)));
                            chipView.setTextColor(0xff101013);
                            chipView.setTypeface(null, Typeface.BOLD);
                        } else {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0x26ffffff, a.dp(999), 0x1effffff, a.dp(1)));
                            chipView.setTextColor(0xdcebebf5);
                            chipView.setTypeface(null, Typeface.NORMAL);
                        }
                    }
                    if (!previewChips.isEmpty()) {
                        int activeIdx =
                                focusedRowIdx >= 0
                                        ? focusedRowIdx
                                        : Math.max(
                                                0,
                                                Math.min(previewChips.size() - 1, focusedSlot[0]));
                        final TextView activeChip = previewChips.get(activeIdx);
                        previewScroller.post(
                                () -> {
                                    int chipCenter =
                                            activeChip.getLeft() + activeChip.getWidth() / 2;
                                    int targetScroll =
                                            Math.max(
                                                    0, chipCenter - previewScroller.getWidth() / 2);
                                    previewScroller.smoothScrollTo(targetScroll, 0);
                                });
                    }
                };

        final Runnable rebuildSlots =
                () -> {
                    previewStrip.removeAllViews();
                    listContainer.removeAllViews();
                    rowViews.clear();
                    indexBadges.clear();
                    nameViews.clear();
                    hintViews.clear();
                    previewChips.clear();
                    int n = order.size();
                    for (int i = 0; i < n; i++) {
                        TextView chip = a.text("", 11.5f, 0xdcebebf5);
                        chip.setSingleLine(true);
                        chip.setIncludeFontPadding(false);
                        chip.setGravity(Gravity.CENTER);
                        chip.setPadding(a.dp(9), a.dp(5), a.dp(9), a.dp(5));
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                        if (i > 0) clp.leftMargin = a.dp(6);
                        previewStrip.addView(chip, clp);
                        previewChips.add(chip);
                    }
                    for (int i = 0; i < n; i++) {
                        final int slot = i;
                        LinearLayout row = a.row();
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9));
                        row.setId(UiCompat.generateViewId());
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(true);
                        row.setClickable(true);
                        UiCompat.setDefaultFocusHighlightEnabled(row, false);

                        TextView badge = a.text(String.valueOf(i + 1), 12.5f, 0xdcebebf5);
                        badge.setTypeface(null, Typeface.BOLD);
                        badge.setGravity(Gravity.CENTER);
                        badge.setIncludeFontPadding(false);
                        LinearLayout.LayoutParams bLp =
                                new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
                        bLp.rightMargin = a.dp(12);
                        row.addView(badge, bLp);

                        TextView name = a.text("", 15f, MainActivity.WHITE);
                        name.setTypeface(null, Typeface.BOLD);
                        name.setSingleLine(true);
                        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                        TextView hint = a.text("", 12f, 0x99ebebf5);
                        hint.setSingleLine(true);
                        hint.setPadding(a.dp(10), 0, 0, 0);
                        row.addView(hint, new LinearLayout.LayoutParams(-2, -2));

                        rowViews.add(row);
                        indexBadges.add(badge);
                        nameViews.add(name);
                        hintViews.add(hint);

                        row.setOnFocusChangeListener(
                                (v, focused) -> {
                                    if (focused) focusedSlot[0] = slot;
                                    syncAll.run();
                                });
                        row.setOnClickListener(
                                v -> {
                                    if (slot >= order.size()) return;
                                    String key = order.get(slot);
                                    grabbedKey[0] = key.equals(grabbedKey[0]) ? null : key;
                                    syncAll.run();
                                });
                        row.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (slot >= order.size()) return false;
                                    boolean down =
                                            event.getAction() == android.view.KeyEvent.ACTION_DOWN;
                                    boolean isGrabbed = order.get(slot).equals(grabbedKey[0]);
                                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                            || (isGrabbed
                                                    && keyCode
                                                            == android.view.KeyEvent
                                                                    .KEYCODE_DPAD_UP)) {
                                        if (down
                                                && TvPlayerToolbarOrder.moveItem(order, slot, -1)) {
                                            persistOrder.run();
                                            focusedSlot[0] = slot - 1;
                                            rowViews.get(slot - 1).requestFocus();
                                            syncAll.run();
                                        }
                                        return true;
                                    }
                                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                                            || (isGrabbed
                                                    && keyCode
                                                            == android.view.KeyEvent
                                                                    .KEYCODE_DPAD_DOWN)) {
                                        if (down && TvPlayerToolbarOrder.moveItem(order, slot, 1)) {
                                            persistOrder.run();
                                            focusedSlot[0] = slot + 1;
                                            rowViews.get(slot + 1).requestFocus();
                                            syncAll.run();
                                        }
                                        return true;
                                    }
                                    return false;
                                });

                        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, a.dp(46));
                        rLp.bottomMargin = a.dp(6);
                        listContainer.addView(row, rLp);
                    }
                    Button doneRef = footerBtnRefs[2];
                    for (int i = 0; i < rowViews.size(); i++) {
                        rowViews.get(i)
                                .setNextFocusUpId(
                                        i == 0
                                                ? rowViews.get(0).getId()
                                                : rowViews.get(i - 1).getId());
                        rowViews.get(i)
                                .setNextFocusDownId(
                                        i == rowViews.size() - 1
                                                ? (doneRef != null
                                                        ? doneRef.getId()
                                                        : rowViews.get(i).getId())
                                                : rowViews.get(i + 1).getId());
                    }
                    if (!rowViews.isEmpty()) {
                        int lastId = rowViews.get(rowViews.size() - 1).getId();
                        for (Button fb : footerBtnRefs) {
                            if (fb != null) fb.setNextFocusUpId(lastId);
                        }
                    }
                    syncAll.run();
                };

        LinearLayout footer = a.row();
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setClipChildren(false);
        footer.setClipToPadding(false);

        final Button toggleActionsBtn =
                a.navButton(
                        "增减按钮",
                        "toolbar-order-toggle-actions",
                        () -> {
                            grabbedKey[0] = null;
                            final java.util.List<String> pool =
                                    TvPlayerToolbarOrder.editableKeys(modernStyle, live);
                            LinearLayout choices = a.vertical();
                            for (String chosen : pool) {
                                final Button choice =
                                        a.navButton("", "toolbar-choice-" + chosen, () -> {});
                                Runnable update =
                                        () ->
                                                choice.setText(
                                                        (order.contains(chosen)
                                                                        ? "已显示 · "
                                                                        : "添加 · ")
                                                                + TvPlayerToolbarOrder
                                                                        .settingsLabel(chosen));
                                update.run();
                                choices.addView(choice);
                                choice.setOnClickListener(
                                        button -> {
                                            if (order.contains(chosen)) {
                                                if (order.size() <= 2) {
                                                    a.toast("主栏至少需保留 2 个按钮");
                                                    return;
                                                }
                                                order.remove(chosen);
                                            } else {
                                                if (order.size()
                                                        >= TvPlayerToolbarOrder
                                                                .MAX_CUSTOM_TOOLBAR_ITEMS) {
                                                    a.toast("主栏最多显示 12 个按钮，请先移除不常用项");
                                                    return;
                                                }
                                                int moreIdx =
                                                        order.indexOf(
                                                                TvPlayerToolbarOrder.KEY_MORE);
                                                if (moreIdx >= 0) order.add(moreIdx, chosen);
                                                else order.add(chosen);
                                            }
                                            persistOrder.run();
                                            focusedSlot[0] =
                                                    Math.min(
                                                            focusedSlot[0],
                                                            Math.max(0, order.size() - 1));
                                            rebuildSlots.run();
                                            update.run();
                                        });
                            }
                            new AppDialog.Builder(a)
                                    .setTitle("添加或移除主栏按钮")
                                    .setView(choices)
                                    .setPositiveButton("完成", null)
                                    .show();
                        });
        final Button resetBtn =
                a.navButton(
                        "恢复默认顺序",
                        "toolbar-order-reset",
                        () -> {
                            grabbedKey[0] = null;
                            order.clear();
                            order.addAll(TvPlayerToolbarOrder.resolveOrder("", modernStyle, live));
                            android.content.SharedPreferences.Editor edit = a.prefs.edit();
                            if (!live && !a.prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER)) {
                                edit.putString(
                                        Prefs.TV_LIVE_TOOLBAR_ORDER,
                                        TvPlayerToolbarOrder.saved(a.prefs, false));
                            }
                            edit.putString(orderKey, "").apply();
                            changed[0] = true;
                            focusedSlot[0] = 0;
                            rebuildSlots.run();
                            if (!rowViews.isEmpty()) rowViews.get(0).requestFocus();
                            a.toast("已恢复新版默认按钮顺序");
                        });
        final Button doneBtn = a.navButton("完成", "toolbar-order-done", dialog::dismiss);

        footerBtnRefs[0] = toggleActionsBtn;
        footerBtnRefs[1] = resetBtn;
        footerBtnRefs[2] = doneBtn;

        for (final Button fb : footerBtnRefs) {
            fb.setId(UiCompat.generateViewId());
            UiCompat.setDefaultFocusHighlightEnabled(fb, false);
            fb.setOnFocusChangeListener(
                    (v, f) -> {
                        if (f && grabbedKey[0] != null) {
                            grabbedKey[0] = null;
                            syncAll.run();
                        }
                        FocusMotion.style(
                                a,
                                fb,
                                f,
                                0xff282832,
                                MainActivity.WHITE,
                                19,
                                0xffe6e6ee,
                                MainActivity.DARK,
                                false,
                                1.02f);
                    });
        }
        toggleActionsBtn.setNextFocusDownId(toggleActionsBtn.getId());
        toggleActionsBtn.setNextFocusLeftId(doneBtn.getId());
        toggleActionsBtn.setNextFocusRightId(resetBtn.getId());
        resetBtn.setNextFocusDownId(resetBtn.getId());
        resetBtn.setNextFocusLeftId(toggleActionsBtn.getId());
        resetBtn.setNextFocusRightId(doneBtn.getId());
        doneBtn.setNextFocusDownId(doneBtn.getId());
        doneBtn.setNextFocusLeftId(resetBtn.getId());
        doneBtn.setNextFocusRightId(toggleActionsBtn.getId());

        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        tLp.rightMargin = a.dp(8);
        footer.addView(toggleActionsBtn, tLp);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        resetLp.rightMargin = a.dp(8);
        footer.addView(resetBtn, resetLp);
        footer.addView(doneBtn, new LinearLayout.LayoutParams(0, a.dp(42), 1f));

        TvScrollView scroller = new TvScrollView(a);
        scroller.setFocusFrameEnabled(false);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.addView(listContainer, new ScrollView.LayoutParams(-1, -2));

        FrameLayout viewport =
                new FrameLayout(a) {
                    @Override
                    protected void dispatchDraw(Canvas c) {
                        int save = c.save();
                        c.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(c);
                        c.restoreToCount(save);
                    }
                };
        viewport.setTag("scroll-viewport-clip");
        viewport.setClipChildren(true);
        viewport.setClipToPadding(true);
        viewport.addView(scroller, new FrameLayout.LayoutParams(-1, -1));

        int screenW = a.root != null && a.root.getWidth() > 0 ? a.root.getWidth() : a.windowWidth();
        int screenH =
                a.root != null && a.root.getHeight() > 0 ? a.root.getHeight() : a.windowHeight();
        int width = Math.min(a.dp(720), Math.max(a.dp(240), screenW - a.dp(48)));
        int naturalListH = Math.max(order.size(), 6) * a.dp(52) + a.dp(8);
        int defaultViewportH = a.dp(260);
        panel.addView(viewport, new LinearLayout.LayoutParams(-1, defaultViewportH));
        a.gap(panel, 12);
        panel.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        rebuildSlots.run();
        panel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int chromeH = Math.max(0, panel.getMeasuredHeight() - defaultViewportH);
        int outerMarginY = a.dp(44);
        int maxDialogH = Math.max(a.dp(160), screenH - outerMarginY);
        int maxListH = AppDialog.computeMaxContentHeight(screenH, chromeH, outerMarginY, a.dp(110));
        boolean needOuterScroll = maxListH < a.dp(96);
        int resolvedListH =
                needOuterScroll
                        ? Math.min(naturalListH, a.dp(200))
                        : Math.max(a.dp(72), Math.min(naturalListH, maxListH));
        viewport.setLayoutParams(new LinearLayout.LayoutParams(-1, resolvedListH));

        dialog.setOnKeyListener(
                (d, keyCode, event) -> {
                    if (grabbedKey[0] != null
                            && (keyCode == android.view.KeyEvent.KEYCODE_BACK
                                    || keyCode == android.view.KeyEvent.KEYCODE_ESCAPE)) {
                        if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                            grabbedKey[0] = null;
                            syncAll.run();
                        }
                        return true;
                    }
                    return false;
                });

        dialog.setOnDismissListener(
                d -> {
                    if (fromPlayer) {
                        if (changed[0] && onApplied != null) {
                            onApplied.run();
                        } else if (onBackToMore != null) {
                            onBackToMore.run();
                        }
                        return;
                    }
                    if (changed[0]) {
                        if (a.current != null) {
                            a.current.focus = "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER;
                        }
                        a.refresh();
                    } else if (returnFocus != null && UiCompat.isAttached(returnFocus)) {
                        returnFocus.requestFocus();
                    }
                });

        if (needOuterScroll) {
            TvScrollView outer = new TvScrollView(a);
            outer.setVerticalScrollBarEnabled(false);
            outer.addView(panel, new android.widget.ScrollView.LayoutParams(width, -2));
            dialog.setContentView(
                    outer, new android.view.ViewGroup.LayoutParams(width, maxDialogH));
        } else {
            dialog.setContentView(panel);
        }
        dialog.show();
        android.view.Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(width, needOuterScroll ? maxDialogH : -2);
            w.setGravity(Gravity.CENTER);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.dimAmount = 0.56f;
            w.setAttributes(attrs);
            w.getDecorView().setSystemUiVisibility(5894);
        }
        if (!rowViews.isEmpty()) {
            rowViews.get(0).requestFocus();
            rowViews.get(0)
                    .post(
                            () -> {
                                if (!rowViews.isEmpty()) rowViews.get(0).requestFocus();
                            });
        }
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
                new String[] {"2 个 · 轻量", "4 个 · 均衡", "6 个 · 快速"},
                new int[] {2, 4, 6},
                6);
        ints(
                "单个来源等待时间",
                Prefs.SEARCH_TIMEOUT,
                new String[] {"10 秒", "20 秒", "30 秒"},
                new int[] {10, 20, 30},
                20);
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
        if (!a.privateMode) {
            link(
                    "局域网蜘蛛网关",
                    SpiderGatewayDialog.statusSummary(a),
                    "settings-spider-gateway",
                    () -> SpiderGatewayDialog.show(a));
        }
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
                "重新查看新手引导",
                "重温功能导览并重新启用首播手势提示",
                "settings-replay-onboarding",
                () -> {
                    OnboardingScreen.resetForReplay(a);
                    a.showOnboarding(true);
                });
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
        String text = AppLog.dump();
        new AppDialog.Builder(a)
                .setTitle("运行日志")
                .setMessage(text.isEmpty() ? "当前运行正常，暂无异常或告警记录。" : text)
                .setNeutralButton(
                        "清空记录",
                        (d, i) -> {
                            AppLog.clear();
                            a.toast("已清空运行日志");
                        })
                .setPositiveButton("关闭", null)
                .show();
    }

    void toggle(String title, String key, boolean defaultValue, Runnable after) {
        toggle(title, "", key, defaultValue, after);
    }

    void toggle(
            String title, String subtitleNote, String key, boolean defaultValue, Runnable after) {
        boolean tv = a.isTvDevice();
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
            noteView = a.text(subtitleNote.trim(), 12f, 0xa8ebebf5);
            noteView.setPadding(0, a.dp(3), 0, 0);
            copy.addView(noteView);
        } else {
            noteView = null;
        }
        final TextView caption = tv ? null : a.text(initial ? "开启" : "关闭", 12.5f, 0xa8ebebf5);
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
                                                        a.refresh();
                                                        a.toast("壁纸已更新");
                                                    });
                                        } catch (Exception error) {
                                            a.ui.post(() -> a.notice("图片无法读取，请检查图片地址和格式。"));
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
}
