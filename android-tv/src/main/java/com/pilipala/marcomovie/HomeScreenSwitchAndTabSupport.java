package com.pilipala.marcomovie;

import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

/**
 * In-place site switch anchor alignment, inline filter toggling, and category tab-strip rendering
 * extracted from {@link HomeScreen}.
 */
final class HomeScreenSwitchAndTabSupport {
    private HomeScreenSwitchAndTabSupport() {}

    static boolean applySwitchAnchorStep(
            HomeScreen h, HomeSourceSwitchAnchor anchor, boolean consumeNow) {
        MainActivity a = h.a;
        if (!h.active() || h.pendingSwitchAnchor != anchor) return false;
        if (!anchor.canApplyFocus(
                h.ticket,
                h.sourceSwitchSerial,
                h.site == null ? "" : h.site.key,
                h.hasModalDialogOpen())) {
            return false;
        }
        boolean layoutMeasured = false;
        if (a.scroll != null && a.scroll.getChildCount() > 0 && h.source != null) {
            View scrollChild = a.scroll.getChildAt(0);
            int contentH = scrollChild.getHeight();
            int viewportH = a.scroll.getHeight();
            layoutMeasured = contentH > 0 && viewportH > 0 && h.source.getHeight() > 0;
            int desiredY =
                    layoutMeasured
                            ? HomeSourceSwitchAnchor.computeAlignedScrollY(
                                    h.viewTopInScrollContent(h.source),
                                    anchor.anchorRelTopPx,
                                    contentH,
                                    viewportH)
                            : anchor.fallbackScrollY;
            if (a.scroll instanceof TvScrollView) {
                ((TvScrollView) a.scroll).suppressNextReveal = true;
            }
            a.scroll.scrollTo(0, desiredY);
            if (a.homeDock != null) a.homeDock.syncScrollYImmediate(desiredY);
            h.syncBackdropScrollState(desiredY);
            if (h.ambient != null) {
                h.ambient.setScrollReveal(
                        HomeAmbient.computeScrollReveal(desiredY, h.curatedHeroHeightPx));
            }
            if (a.current != null) a.current.scroll = desiredY;
        }
        if (h.source != null && h.source.isShown() && h.source.isFocusable()) {
            if (a.scroll instanceof TvScrollView) {
                ((TvScrollView) a.scroll).suppressNextReveal = true;
            }
            h.source.requestFocus();
            a.autoFocus = h.source;
            if (a.current != null) a.current.focus = "source-switcher";
        }
        if (consumeNow && layoutMeasured) {
            anchor.consume();
        }
        return layoutMeasured;
    }

    static void alignSwitchAnchorIfActive(final HomeScreen h, final boolean consumeAfterAlign) {
        final MainActivity a = h.a;
        final HomeSourceSwitchAnchor anchor = h.pendingSwitchAnchor;
        if (anchor == null) return;
        final String curKey = h.site == null ? "" : h.site.key;
        if (!anchor.canApplyFocus(h.ticket, h.sourceSwitchSerial, curKey, h.hasModalDialogOpen())) {
            h.detachPendingAnchorLayoutListener();
            return;
        }
        applySwitchAnchorStep(h, anchor, false);
        h.detachPendingAnchorLayoutListener();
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
                    h.detachPendingAnchorLayoutListener();
                    applySwitchAnchorStep(h, anchor, consumeAfterAlign);
                    if (consumeAfterAlign && !anchor.consumed && h.pendingSwitchAnchor == anchor) {
                        anchor.consume();
                    }
                };
        ViewTreeObserver.OnGlobalLayoutListener l =
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (settled[0]) {
                            h.detachPendingAnchorLayoutListener();
                            return;
                        }
                        if (!h.active() || h.pendingSwitchAnchor != anchor) {
                            settled[0] = true;
                            h.detachPendingAnchorLayoutListener();
                            return;
                        }
                        if (!anchor.canApplyFocus(
                                h.ticket,
                                h.sourceSwitchSerial,
                                h.site == null ? "" : h.site.key,
                                h.hasModalDialogOpen())) {
                            settled[0] = true;
                            h.detachPendingAnchorLayoutListener();
                            return;
                        }
                        finalizeAlign.run();
                    }
                };
        h.pendingAnchorLayoutListener = l;
        h.pendingAnchorLayoutHost = host;
        try {
            host.getViewTreeObserver().addOnGlobalLayoutListener(l);
        } catch (RuntimeException ignored) {
            h.pendingAnchorLayoutListener = null;
            h.pendingAnchorLayoutHost = null;
        }
        host.post(finalizeAlign);
    }

    static void switchSiteInPlace(
            HomeScreen h, Cms.Site nextSite, int anchorRelTopPx, int fallbackScrollY) {
        MainActivity a = h.a;
        if (!h.active() || nextSite == null) return;
        if (h.sourceLibraryHost != null && h.sourceLibraryHost.getVisibility() != View.VISIBLE) {
            h.sourceLibraryHost.setVisibility(View.VISIBLE);
        }
        if (h.libraryAction != null) h.libraryAction.setVisibility(View.GONE);
        h.detachPendingAnchorLayoutListener();
        h.cancelGrid();
        if (h.pendingTabSwitch != null) {
            a.ui.removeCallbacks(h.pendingTabSwitch);
            h.pendingTabSwitch = null;
        }
        a.cancelPageRequests();
        h.request++;
        h.gridEpoch++;
        h.sourceSwitchSerial++;
        h.busy = false;
        h.pendingFocus = null;

        h.site = nextSite;
        h.snapshot = null;
        h.state = new HomeScreen.State(nextSite.key);
        h.state.engineEpoch = a.engineEpoch;
        if (a.current != null) {
            a.current.homeState = h.state;
            a.current.focus = "source-switcher";
        }
        h.pendingSwitchAnchor =
                new HomeSourceSwitchAnchor(
                        h.ticket,
                        h.sourceSwitchSerial,
                        nextSite.key,
                        "source-switcher",
                        anchorRelTopPx,
                        fallbackScrollY);

        if (h.source != null) {
            String cleanNext = SourceDisplayName.format(a, nextSite.name);
            h.source.setText(cleanNext);
            h.source.setContentDescription("当前线路：" + cleanNext + "，按确认键切换");
        }
        if (h.filterToggle != null) {
            h.filterToggle.setVisibility(
                    SourceController.isConfigOrNetdiskSite(nextSite) ? View.GONE : View.VISIBLE);
            h.updateFilterToggle();
        }
        if (h.filters != null) h.filters.removeAllViews();
        h.tabs.clear();
        h.tabIds.clear();
        if (h.inlineFilters != null) {
            h.inlineFilters.clearViews();
            h.inlineFilters.mode = "none";
            h.inlineFilters.schema = "";
            h.inlineFilters.setVisibility(View.GONE);
        }
        h.clearGrid();
        if (h.earlier != null) h.earlier.setVisibility(View.GONE);
        if (h.more != null) h.more.setVisibility(View.GONE);
        if (h.status != null) {
            h.status.setText("正在加载 " + nextSite.name + "…");
            h.status.setVisibility(View.VISIBLE);
        }
        h.wireNavigation();
        alignSwitchAnchorIfActive(h, false);

        HomeScreen.Snapshot saved = a.homeData.get(nextSite.key);
        if (saved != null
                && !saved.videos.isEmpty()
                && System.currentTimeMillis() - saved.time < 300000) {
            h.snapshot = saved;
            h.renderSnapshot();
            return;
        }
        if (!a.reduced && (nextSite.api == null || !nextSite.api.contains("fixture.test"))) {
            HomeScreen.Snapshot disk = HomeScreen.readDiskSnapshot(a, nextSite.key);
            if (disk != null && !disk.videos.isEmpty()) {
                h.snapshot = disk;
                a.homeData.put(nextSite.key, disk);
                h.renderSnapshot();
                if (h.needsLibraryRefresh(disk, a.isTvDevice())) {
                    h.refreshHomeSilently();
                }
                return;
            }
        }
        h.loadHome();
    }

    static void showFilters(HomeScreen h) {
        MainActivity a = h.a;
        if (h.snapshot == null || SourceController.isConfigOrNetdiskSite(h.site)) return;
        if (a.isTvDevice()) {
            if (h.state.category.isEmpty() && !h.snapshot.categories.isEmpty()) {
                boolean wasApplying = h.applyingFilters;
                h.applyingFilters = true;
                try {
                    String firstCat = h.snapshot.categories.get(0).id;
                    h.state.category = firstCat;
                    h.state.filtersExpanded = true;
                    h.state.ready = false;
                    h.busy = false;
                    h.choose(firstCat, false);
                    View target = h.inlineFilters != null ? h.inlineFilters.firstSelectedChip() : null;
                    if (target != null) target.requestFocus();
                } finally {
                    h.applyingFilters = wasApplying;
                }
                return;
            }
            if (h.state.category.isEmpty()) {
                a.toast("当前线路暂无可筛选的分类");
                return;
            }
            boolean wasApplying = h.applyingFilters;
            h.applyingFilters = true;
            try {
                h.state.filtersExpanded = !h.state.filtersExpanded;
                if (h.inlineFilters != null) h.inlineFilters.render();
                updateTabs(h);
                h.wireNavigation();
                if (h.state.filtersExpanded && h.inlineFilters != null) {
                    View target = h.inlineFilters.firstSelectedChip();
                    if (target != null) target.requestFocus();
                }
            } finally {
                h.applyingFilters = wasApplying;
            }
            return;
        }
        VideoFilterDialog.show(a, h.filterDefinitions(), h.state.selectedFilters, h::applyFilters);
    }

    static void applyFilters(HomeScreen h) {
        MainActivity a = h.a;
        String category = h.state.category;
        if (category.isEmpty()
                && !h.state.selectedFilters.isEmpty()
                && h.snapshot != null
                && !h.snapshot.categories.isEmpty()) {
            category = h.snapshot.categories.get(0).id;
        }
        View currentFocus = a.getCurrentFocus();
        String currentTag = currentFocus == null ? "" : String.valueOf(currentFocus.getTag());
        boolean fromSummaryReset =
                "home-filter-reset".equals(currentTag) && !h.state.filtersExpanded;
        View selTab = h.selectedTab();
        String selTabTag = selTab != null ? String.valueOf(selTab.getTag()) : "home-video:0";
        String focusTag =
                currentTag.startsWith("home-filter:")
                                || ("home-filter-reset".equals(currentTag)
                                        && h.state.filtersExpanded)
                        ? currentTag
                        : a.isTvDevice()
                                ? (fromSummaryReset ? "home-video:0" : selTabTag)
                                : "home-filters";
        h.applyingFilters = true;
        try {
            if (fromSummaryReset && selTab != null) {
                selTab.requestFocus();
            }
            h.state.category = category;
            h.state.ready = false;
            h.busy = false;
            if (a.current != null) a.current.focus = focusTag;
            h.choose(category, false);
            if (fromSummaryReset) {
                View firstCard = a.root != null ? a.root.findViewWithTag("home-video:0") : null;
                if (firstCard != null) firstCard.requestFocus();
                else h.pendingFocus = "home-video:0";
            } else {
                View filter = a.root != null ? a.root.findViewWithTag(focusTag) : null;
                if (filter != null) {
                    filter.requestFocus();
                }
            }
        } finally {
            h.applyingFilters = false;
        }
    }

    static void addTab(HomeScreen h, String label, String id, int index) {
        MainActivity a = h.a;
        TextView button =
                h.pill(
                        label,
                        "home-tab:" + index,
                        () -> {
                            if (h.pendingTabSwitch != null) {
                                a.ui.removeCallbacks(h.pendingTabSwitch);
                                h.pendingTabSwitch = null;
                            }
                            h.choose(id, true);
                        });
        h.tabIds.put(button, id);
        button.setOnFocusChangeListener(
                (v, f) -> {
                    styleTab(h, button);
                    if (h.filters != null) h.filters.invalidate();
                    if (!f || h.buildingTabs || h.applyingFilters || !h.active()) return;
                    if (h.filters != null) h.filters.selection.select(button);
                    scrollCategoryIntoView(h, button);
                    if (h.pendingTabSwitch != null) {
                        a.ui.removeCallbacks(h.pendingTabSwitch);
                        h.pendingTabSwitch = null;
                    }
                    if (!id.equals(h.state.category)) {
                        if (a.reduced) {
                            h.choose(id, true);
                        } else {
                            h.pendingTabSwitch =
                                    () -> {
                                        h.pendingTabSwitch = null;
                                        if (button.hasFocus()
                                                && h.active()
                                                && !id.equals(h.state.category)) {
                                            h.choose(id, true);
                                        }
                                    };
                            a.ui.postDelayed(h.pendingTabSwitch, 110);
                        }
                    }
                });
        addTabView(h, button);
    }

    static void addTabView(HomeScreen h, TextView button) {
        MainActivity a = h.a;
        button.setSingleLine(true);
        button.setMaxLines(1);
        button.setEllipsize(null);
        button.setMinHeight(a.dp(Math.round(34 * h.navScale)));
        int padH = a.dp(Math.round(15 * h.navScale));
        int padV = a.dp(Math.round(8 * h.navScale));
        button.setPadding(padH, padV, padH, padV);
        h.filters.addView(button, new ViewGroup.LayoutParams(-2, -2));
        h.tabs.add(button);
    }

    static void styleTab(HomeScreen h, TextView b) {
        String id = h.tabIds.get(b);
        boolean selected = h.state.category.equals(id);
        styleCategory(h, b, selected);
        b.setContentDescription(b.getText());
    }

    static void styleCategory(HomeScreen h, TextView b, boolean selected) {
        b.setSelected(selected);
        FocusMotion.style(
                h.a,
                b,
                false,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Math.round(17 * h.navScale),
                MainActivity.WHITE,
                MainActivity.WHITE,
                false,
                1f);
        b.setBackground(null);
        b.setTextColor(selected ? Color.WHITE : 0xffc8d0df);
        if (selected) {
            h.filters.selection.select(b);
            scrollCategoryIntoView(h, b);
        }
    }

    static void scrollCategoryIntoView(HomeScreen h, View tab) {
        if (h.categoryScroll == null || tab == null) return;
        h.categoryScroll.post(
                () -> {
                    if (h.categoryScroll == null || !tab.isAttachedToWindow()) return;
                    View focus = h.a.getCurrentFocus();
                    if (h.tabs.contains(focus) ? focus != tab : !tab.isSelected()) return;
                    int vw = h.categoryScroll.getWidth();
                    if (vw <= 0) return;
                    int maxScroll = Math.max(0, h.filters.getWidth() - vw);
                    int desired =
                            tab.getWidth() >= vw
                                    ? tab.getLeft()
                                    : tab.getLeft() - (vw - tab.getWidth()) / 2;
                    int targetX = Math.max(0, Math.min(maxScroll, desired));
                    if (h.a.reduced) h.categoryScroll.scrollTo(targetX, 0);
                    else h.categoryScroll.smoothScrollTo(targetX, 0);
                });
    }

    static void collapseFiltersForBrowsing(HomeScreen h) {
        if (h.buildingTabs || h.applyingFilters || h.state == null || !h.state.filtersExpanded)
            return;
        h.state.filtersExpanded = false;
        if (h.inlineFilters != null) h.inlineFilters.render();
        updateTabs(h);
        h.wireNavigation();
        h.a.body.post(
                () -> {
                    if (!h.active()) return;
                    h.wireNavigation();
                    View focused = h.a.getCurrentFocus();
                    if (focused != null && h.a.scroll instanceof TvScrollView) {
                        ((TvScrollView) h.a.scroll).reveal(focused);
                    }
                });
    }

    static void updateTabs(HomeScreen h) {
        MainActivity a = h.a;
        for (View v : h.tabs) {
            TextView b = (TextView) v;
            if (h.tabIds.get(b) != null) {
                styleTab(h, b);
            } else if ("home-filters".equals(b.getTag())) {
                b.setText(
                        (h.state.selectedFilters.isEmpty()
                                        ? "筛选"
                                        : "筛选 · " + h.state.selectedFilters.size())
                                + (a.isTvDevice() ? h.state.filtersExpanded ? "  ⌃" : "  ⌄" : ""));
                b.setContentDescription((h.state.filtersExpanded ? "收起" : "展开") + "类型、国家地区、年份筛选");
            } else {
                boolean hidden = false;
                String name = "更多分类";
                if (h.snapshot != null && h.snapshot.categories != null) {
                    int visibleLimit =
                            SourceController.isConfigOrNetdiskSite(h.site)
                                    ? Math.min(16, h.snapshot.categories.size())
                                    : 4;
                    for (int i = visibleLimit; i < h.snapshot.categories.size(); i++) {
                        if (h.snapshot.categories.get(i).id.equals(h.state.category)) {
                            hidden = true;
                            name = h.snapshot.categories.get(i).name;
                            break;
                        }
                    }
                }
                b.setText(name + "  ⌄");
                if (hidden) {
                    styleCategory(h, b, true);
                } else {
                    b.setSelected(false);
                    FocusMotion.style(
                            a,
                            b,
                            b.hasFocus(),
                            0xff24242b,
                            0xff36363e,
                            Math.round(17 * h.navScale),
                            MainActivity.WHITE,
                            MainActivity.WHITE,
                            true,
                            1.02f);
                }
            }
        }
        if (h.inlineFilters != null) h.inlineFilters.render();
        h.updateFilterToggle();
    }
}
