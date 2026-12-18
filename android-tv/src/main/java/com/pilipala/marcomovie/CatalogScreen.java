package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Category listing, paginated video grid browsing, and watch history management extracted from
 * {@link MainActivity}.
 */
final class CatalogScreen {
    private CatalogScreen() {}

    private static final long LISTING_CACHE_TTL_MS = 5L * 60L * 1000L;
    private static final int LISTING_CACHE_MAX = 24;

    private interface ListingPairRenderer {
        void render(Object[] pair);
    }

    private static final class CachedListing {
        final Cms.Listing listing;
        final long savedAtMs;

        CachedListing(Cms.Listing listing, long savedAtMs) {
            this.listing = listing;
            this.savedAtMs = savedAtMs;
        }
    }

    private static final java.util.Map<String, CachedListing> LISTING_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, CachedListing>(LISTING_CACHE_MAX + 1, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                java.util.Map.Entry<String, CachedListing> eldest) {
                            return size() > LISTING_CACHE_MAX;
                        }
                    });

    private static String listingCacheKey(
            MainActivity a, Cms.Site s, String cat, int page, String search) {
        String sk = s != null && s.key != null ? s.key : "";
        String ck = cat != null ? cat : "";
        String qk = search != null ? search : "";
        return a.engineEpoch + "|" + sk + "|" + ck + "|" + page + "|" + qk;
    }

    /** Modern 10-foot Chinese page header replacing legacy ASCII eyebrows and 82x32dp back buttons. */
    static void addModernHeader(
            MainActivity a, String titleText, String metaText, View... actions) {
        LinearLayout header = a.row();
        header.setTag("catalog-modern-header");
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        TextView heading = a.text(titleText == null ? "" : titleText, 28, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(-2, -2));

        if (metaText != null && !metaText.trim().isEmpty()) {
            TextView pill = a.text(metaText.trim(), 12, 0xccebebf5);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setSingleLine(true);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setPadding(a.dp(12), a.dp(5), a.dp(12), a.dp(5));
            pill.setBackground(TvV17Surface.rounded(0x22ffffff, a.dp(999), 0, 0));
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
            pillLp.leftMargin = a.dp(14);
            header.addView(pill, pillLp);
        }

        header.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));

        if (actions != null) {
            for (View act : actions) {
                if (act == null) continue;
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, a.dp(38));
                alp.leftMargin = a.dp(10);
                header.addView(act, alp);
            }
        }
        a.body.addView(header, new LinearLayout.LayoutParams(-1, -2));
        a.gap(a.body, 18);
    }

    static Button buildHeaderPill(
            MainActivity a, String label, String tag, Runnable onClick) {
        Button b = a.navButton(label, tag, onClick);
        b.setMinimumHeight(a.dp(38));
        b.setMinHeight(a.dp(38));
        b.setPadding(a.dp(16), 0, a.dp(16), 0);
        return b;
    }

    static void categories(MainActivity a, Cms.Site s) {
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed();
        }
        a.prefs.edit().putString(Prefs.SELECTED_SITE, s.key).apply();
        a.renderPage("", "");
        a.body.setPadding(a.dp(48), a.dp(24), a.dp(48), a.dp(36));
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);

        Button searchBtn = buildHeaderPill(a, "全局搜索", "search", a::globalSearchDialog);
        Button latestBtn =
                buildHeaderPill(
                        a,
                        "最新内容",
                        "latest",
                        () ->
                                a.open(
                                        new MainActivity.Screen(
                                                () -> videos(a, s, "", "最新内容", 1, null)),
                                        true));
        Button backBtn = buildHeaderPill(a, "‹ 返回", "catalog-back", a::onBackPressed);
        addModernHeader(a, s.name, "选择分类", searchBtn, latestBtn, backBtn);

        a.load(
                "正在读取分类…",
                () -> Cms.categories(a.engine(s).home()),
                cats -> {
                    if (cats.isEmpty()) {
                        a.paragraph("来源没有返回分类，可尝试“最新内容”或搜索。");
                        return;
                    }
                    int cols = a.isTvDevice() ? 4 : 2;
                    List<View> pills = new ArrayList<>(cats.size());
                    LinearLayout row = null;
                    for (int i = 0; i < cats.size(); i++) {
                        final Cms.Category c = cats.get(i);
                        if (i % cols == 0) {
                            row = a.row();
                            row.setClipChildren(false);
                            row.setClipToPadding(false);
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                            rlp.bottomMargin = a.dp(12);
                            a.body.addView(row, rlp);
                        }
                        final Button pill = new Button(a);
                        pill.setId(View.generateViewId());
                        pill.setTag("category:" + c.id);
                        pill.setText(c.name);
                        pill.setAllCaps(false);
                        pill.setTextSize(15f);
                        pill.setTypeface(null, Typeface.BOLD);
                        pill.setSingleLine(true);
                        pill.setEllipsize(TextUtils.TruncateAt.END);
                        pill.setGravity(Gravity.CENTER);
                        pill.setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(14));
                        pill.setMinHeight(a.dp(52));
                        pill.setMinimumHeight(a.dp(52));
                        pill.setFocusable(true);
                        pill.setFocusableInTouchMode(true);
                        pill.setClickable(true);
                        UiCompat.setDefaultFocusHighlightEnabled(pill, false);
                        final GradientDrawable bg =
                                TvV17Surface.rounded(TvV17Theme.SURFACE_CARD, a.dp(14), 0, 0);
                        pill.setBackground(bg);
                        pill.setTextColor(TvV17Theme.TEXT);
                        a.pressFeedback(pill);
                        pill.setOnClickListener(
                                v ->
                                        a.open(
                                                new MainActivity.Screen(
                                                        () -> videos(a, s, c.id, c.name, 1, null)),
                                                true));
                        final FocusMotion.SpringHandle spring =
                                FocusMotion.bindCustomSpring(
                                        a,
                                        pill,
                                        1.045f,
                                        p -> {
                                            FocusMotion.unclipAncestors(pill);
                                            bg.setColor(
                                                    FocusMotion.lerpColor(
                                                            TvV17Theme.SURFACE_CARD,
                                                            TvV17Theme.FOCUS,
                                                            p));
                                            pill.setTextColor(
                                                    FocusMotion.lerpColor(
                                                            TvV17Theme.TEXT,
                                                            TvV17Theme.FOCUS_TEXT,
                                                            p));
                                        });
                        pill.setOnFocusChangeListener((v, f) -> spring.setFocused(f));
                        LinearLayout.LayoutParams lp =
                                new LinearLayout.LayoutParams(0, a.dp(56), 1f);
                        if (i % cols < cols - 1) lp.rightMargin = a.dp(12);
                        row.addView(pill, lp);
                        pills.add(pill);
                        if (i == 0 && a.isTvDevice()) a.tvInitialFocus = pill;
                    }
                    int rem = cats.size() % cols;
                    if (rem > 0 && row != null) {
                        for (int k = rem; k < cols; k++) {
                            LinearLayout.LayoutParams blank =
                                    new LinearLayout.LayoutParams(0, 1, 1f);
                            if (k < cols - 1) blank.rightMargin = a.dp(12);
                            row.addView(new View(a), blank);
                        }
                    }
                    for (int i = 0; i < pills.size(); i++) {
                        View cur = pills.get(i);
                        int r = i / cols;
                        int col = i % cols;
                        if (col > 0) cur.setNextFocusLeftId(pills.get(i - 1).getId());
                        if (col + 1 < cols && i + 1 < pills.size())
                            cur.setNextFocusRightId(pills.get(i + 1).getId());
                        if (r > 0) cur.setNextFocusUpId(pills.get((r - 1) * cols + col).getId());
                        int downIdx = (r + 1) * cols + col;
                        if (downIdx < pills.size())
                            cur.setNextFocusDownId(pills.get(downIdx).getId());
                    }
                    if (a.tvInitialFocus != null) {
                        final View focusTarget = a.tvInitialFocus;
                        a.ui.post(focusTarget::requestFocus);
                    }
                });
    }

    static Cms.Video probeEmptyFolderDetail(
            SourceEngine selected, String folderId, String fallbackTitle) {
        if (selected == null || folderId == null || folderId.trim().isEmpty()) return null;
        try {
            String raw = selected.detail(folderId.trim());
            if (raw == null || raw.trim().isEmpty()) return null;
            Cms.Listing det = Cms.listing(raw);
            if (det == null || det.videos.isEmpty()) return null;
            Cms.Video v = det.videos.get(0);
            if (v == null || v.lines == null || v.lines.isEmpty()) return null;
            if (v.id == null || v.id.trim().isEmpty()) v.id = folderId.trim();
            if ((v.title == null || v.title.trim().isEmpty())
                    && fallbackTitle != null
                    && !fallbackTitle.trim().isEmpty()) {
                v.title = fallbackTitle.trim();
            }
            v.tag = "";
            return v;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void videos(
            MainActivity a, Cms.Site s, String cat, String title, int page, String search) {
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed();
        }
        a.renderPage("", "");
        a.body.setPadding(a.dp(48), a.dp(24), a.dp(48), a.dp(36));
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);

        Button backBtn = buildHeaderPill(a, "‹ 返回", "catalog-back", a::onBackPressed);
        addModernHeader(a, title, s.name + " · 第 " + page + " 页", backBtn);

        final String cacheKey = listingCacheKey(a, s, cat, page, search);
        final ListingPairRenderer renderListingPair =
                pair -> {
                    Cms.Video fallbackVideo = (Cms.Video) pair[1];
                    if (fallbackVideo != null) {
                        a.detail(s, fallbackVideo);
                        return;
                    }
                    Cms.Listing list = (Cms.Listing) pair[0];
                    if (list == null || list.videos.isEmpty()) a.paragraph("这一页没有影片。");
                    int cols =
                            TvLayoutPolicy.catalogColumns(
                                    a.windowWidth() / a.getResources().getDisplayMetrics().density,
                                    a.formFactor,
                                    a.isPortrait());
                    int availPx = Math.max(a.dp(480), a.windowWidth() - a.dp(48) * 2);
                    int cellMarginH = a.dp(6);
                    int cardPadH = a.dp(5);
                    int posterWPx =
                            Math.max(
                                    a.dp(88),
                                    (availPx / Math.max(1, cols)) - cellMarginH * 2 - cardPadH * 2);
                    int posterHPx = Math.round(posterWPx * 1.5f);
                    final java.util.List<java.util.List<ImageView>> rowPosterViews =
                            new java.util.ArrayList<>();
                    final java.util.List<java.util.List<View>> rowCards =
                            new java.util.ArrayList<>();
                    final int[] lastLoadedCenterRow = new int[] {-1};
                    LinearLayout cards = null;
                    for (int i = 0; i < list.videos.size(); i++) {
                        final int rowIdx = i / Math.max(1, cols);
                        if (i % cols == 0) {
                            cards = a.row();
                            cards.setGravity(Gravity.TOP);
                            cards.setClipChildren(false);
                            cards.setClipToPadding(false);
                            a.body.addView(cards);
                            rowPosterViews.add(new java.util.ArrayList<>());
                            rowCards.add(new java.util.ArrayList<>());
                        }
                        Cms.Video v = list.videos.get(i);
                        boolean alistFolder =
                                s.api != null
                                        && s.api.startsWith(AlistEngine.PREFIX)
                                        && "folder".equalsIgnoreCase(v.tag);
                        LinearLayout card = a.vertical();
                        card.setId(View.generateViewId());
                        card.setPadding(cardPadH, a.dp(5), cardPadH, a.dp(10));
                        card.setGravity(Gravity.CENTER_HORIZONTAL);
                        card.setClipChildren(false);
                        card.setClipToPadding(false);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                        lp.setMargins(cellMarginH, a.dp(5), cellMarginH, a.dp(18));
                        cards.addView(card, lp);
                        rowCards.get(rowIdx).add(card);

                        ImageView img = new ImageView(a);
                        TvV17PosterCard.artwork(a, img);
                        FrameLayout art =
                                TvV17PosterCard.wrapArtworkWithDoubanBadge(a, img, v, false);
                        if (!alistFolder && !SourceController.isConfigOrNetdiskActionCard(s, v)) {
                            TvV17PosterCard.attachDoubanBadge(a, art, v);
                        }
                        card.addView(
                                art,
                                new LinearLayout.LayoutParams(
                                        posterWPx,
                                        alistFolder
                                                ? Math.max(a.dp(80), posterWPx / 2)
                                                : posterHPx));
                        if (!alistFolder || !TextUtils.isEmpty(v.poster)) {
                            img.setTag(v.poster);
                            rowPosterViews.get(rowIdx).add(img);
                            if (!a.isTvDevice() || rowIdx < 3) {
                                a.poster(v.poster, img);
                            }
                        }

                        TextView label = a.text(v.title, 15, TvV17Theme.TEXT);
                        label.setTypeface(null, Typeface.BOLD);
                        label.setPadding(a.dp(3), a.dp(9), a.dp(3), 0);
                        label.setMaxLines(2);
                        label.setEllipsize(TextUtils.TruncateAt.END);
                        if (alistFolder) {
                            label.setGravity(Gravity.CENTER_VERTICAL);
                            label.setPadding(a.dp(10), a.dp(4), a.dp(12), a.dp(4));
                            label.setBackgroundColor(
                                    TextUtils.isEmpty(v.poster)
                                            ? TvV17Theme.SURFACE_CARD
                                            : 0xba10131a);
                            art.addView(label, new FrameLayout.LayoutParams(-1, -1));
                            card.setContentDescription(v.title);
                        } else {
                            card.addView(label, new LinearLayout.LayoutParams(-1, -2));
                            TextView remark = a.text(v.remarks, 11.5f, TvV17Theme.MUTED);
                            remark.setMaxLines(1);
                            remark.setEllipsize(TextUtils.TruncateAt.END);
                            remark.setPadding(a.dp(3), a.dp(2), a.dp(3), 0);
                            card.addView(remark, new LinearLayout.LayoutParams(-1, -2));
                        }

                        card.setFocusable(a.isTvDevice());
                        card.setFocusableInTouchMode(a.isTvDevice());
                        card.setClickable(true);
                        UiCompat.setDefaultFocusHighlightEnabled(card, false);
                        card.setTag(i == 0 ? "primary" : "video:" + v.id);
                        if (i == 0) a.tvInitialFocus = card;
                        card.setOnClickListener(view -> a.openListing(s, v));
                        if (a.isTvDevice()) {
                            TvV17PosterCard.focus(a, card, label, false);
                        }
                        card.setOnFocusChangeListener(
                                (view, focus) -> {
                                    if (a.isTvDevice()) {
                                        TvV17PosterCard.focus(a, card, label, focus);
                                        if (focus && rowIdx != lastLoadedCenterRow[0]) {
                                            lastLoadedCenterRow[0] = rowIdx;
                                            int minR = Math.max(0, rowIdx - 1);
                                            int maxR = Math.min(rowPosterViews.size() - 1, rowIdx + 3);
                                            for (int r = minR; r <= maxR; r++) {
                                                for (ImageView iv : rowPosterViews.get(r)) {
                                                    if (iv.getDrawable() == null
                                                            && iv.getTag() instanceof String) {
                                                        a.poster((String) iv.getTag(), iv);
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        FocusMotion.style(
                                                a,
                                                card,
                                                focus,
                                                0,
                                                TvV17Theme.SURFACE_CARD,
                                                12,
                                                MainActivity.WHITE,
                                                MainActivity.WHITE,
                                                true,
                                                1.035f);
                                    }
                                });
                    }
                    if (cards != null) {
                        int remainder = list.videos.size() % cols;
                        if (remainder > 0)
                            for (int i = remainder; i < cols; i++) {
                                LinearLayout.LayoutParams blank =
                                        new LinearLayout.LayoutParams(0, 1, 1);
                                blank.setMargins(cellMarginH, a.dp(5), cellMarginH, a.dp(18));
                                cards.addView(new View(a), blank);
                            }
                    }
                    if (a.isTvDevice() && rowCards.size() > 1) {
                        for (int r = 0; r < rowCards.size(); r++) {
                            java.util.List<View> curRow = rowCards.get(r);
                            java.util.List<View> prevRow = r > 0 ? rowCards.get(r - 1) : null;
                            java.util.List<View> nextRow =
                                    r + 1 < rowCards.size() ? rowCards.get(r + 1) : null;
                            for (int c = 0; c < curRow.size(); c++) {
                                View cell = curRow.get(c);
                                if (prevRow != null && !prevRow.isEmpty()) {
                                    cell.setNextFocusUpId(
                                            prevRow.get(Math.min(c, prevRow.size() - 1)).getId());
                                }
                                if (nextRow != null && !nextRow.isEmpty()) {
                                    cell.setNextFocusDownId(
                                            nextRow.get(Math.min(c, nextRow.size() - 1)).getId());
                                }
                            }
                        }
                    }
                    LinearLayout paging = a.row();
                    paging.setClipChildren(false);
                    paging.setClipToPadding(false);
                    paging.setPadding(0, a.dp(8), 0, a.dp(6));
                    if (page > 1) {
                        Button prevBtn =
                                buildHeaderPill(
                                        a,
                                        "‹ 上一页",
                                        "previous",
                                        () ->
                                                a.open(
                                                        new MainActivity.Screen(
                                                                () ->
                                                                        videos(
                                                                                a, s, cat, title,
                                                                                page - 1, search)),
                                                        false));
                        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, a.dp(38));
                        plp.rightMargin = a.dp(12);
                        paging.addView(prevBtn, plp);
                    }
                    if (page < list.pageCount) {
                        Button nextBtn =
                                buildHeaderPill(
                                        a,
                                        "下一页 ›",
                                        "next",
                                        () ->
                                                a.open(
                                                        new MainActivity.Screen(
                                                                () ->
                                                                        videos(
                                                                                a, s, cat, title,
                                                                                page + 1, search)),
                                                        false));
                        paging.addView(nextBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
                    }
                    a.body.addView(paging);
                    a.restore(a.current);
                };

        CachedListing cached = LISTING_CACHE.get(cacheKey);
        if (cached != null
                && cached.listing != null
                && cached.listing.videos != null
                && !cached.listing.videos.isEmpty()
                && android.os.SystemClock.elapsedRealtime() - cached.savedAtMs
                        <= LISTING_CACHE_TTL_MS) {
            renderListingPair.render(new Object[] {cached.listing, null});
            return;
        }

        a.load(
                "正在读取影片…",
                () -> {
                    SourceEngine selected = a.engine(s);
                    Cms.Listing listing = null;
                    Exception categoryErr = null;
                    try {
                        listing =
                                Cms.listing(
                                        search != null
                                                ? selected.search(search, page)
                                                : selected.category(cat, page));
                    } catch (Exception err) {
                        if (search != null || page != 1 || cat == null || cat.trim().isEmpty()) {
                            throw err;
                        }
                        categoryErr = err;
                    }
                    if (search == null
                            && page == 1
                            && (listing == null || listing.videos.isEmpty())
                            && cat != null
                            && !cat.trim().isEmpty()) {
                        Cms.Video detailFallback = probeEmptyFolderDetail(selected, cat, title);
                        if (detailFallback != null) {
                            return new Object[] {listing, detailFallback};
                        }
                    }
                    if (categoryErr != null) throw categoryErr;
                    if (listing != null && listing.videos != null && !listing.videos.isEmpty()) {
                        LISTING_CACHE.put(
                                cacheKey,
                                new CachedListing(
                                        listing, android.os.SystemClock.elapsedRealtime()));
                    }
                    return new Object[] {listing, null};
                },
                renderListingPair::render);
    }

    static String historyLabel(WatchHistory.Entry e) {
        if (e == null) return "";
        String ep = e.episode == null ? "" : e.episode.trim();
        String prog;
        if (e.complete()) {
            prog = "已看完";
        } else if (e.duration > 0 && e.position > 0 && e.duration > e.position) {
            prog = TvHistoryPage.formatRemainingShort(e.duration - e.position);
        } else {
            prog =
                    PlaybackController.formatTime(e.position)
                            + (e.duration > 0
                                    ? " / " + PlaybackController.formatTime(e.duration)
                                    : "");
        }
        return ep.isEmpty() ? prog : ep + " · " + prog;
    }

    static List<Cms.Site> collectAlternativeHistorySites(MainActivity a, String failedSiteKey) {
        if (a == null || a.config == null || a.config.sites == null) {
            return java.util.Collections.emptyList();
        }
        String selectedKey = a.prefs.getString(Prefs.SELECTED_SITE, "");
        List<Cms.Site> pool = TvDetailHost.cardSearchSites(
                a, TvDetailHost.collectUserSearchableSites(a), selectedKey);
        return TvDetailHost.selectPreSearchSources(pool, selectedKey, failedSiteKey, pool.size());
    }

    static boolean hasAlternativeHistorySources(MainActivity a, String failedSiteKey) {
        return !collectAlternativeHistorySites(a, failedSiteKey).isEmpty();
    }

    static void resumeHistory(MainActivity a, WatchHistory.Entry e) {
        if (a == null || e == null) return;
        if (a.isTvDevice()
                && a.multiSourceStore != null
                && a.configStore != null
                && !a.privateMode) {
            TvMultiSourceStore.State msState = a.multiSourceStore.readState();
            if (msState.initialized) {
                ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                TvMultiSourceStore.SiteResolution res =
                        a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib);
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED
                        && res.activeSite != null
                        && a.available(res.activeSite)) {
                    openHistoryOnSite(a, e, res.activeSite);
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION
                        && res.subscription != null) {
                    final TvMultiSourceStore.SubscriptionRecord sub = res.subscription;
                    final String targetStableKey = res.stableSiteKey;
                    new AppDialog.Builder(a)
                            .setTitle("「" + SourceDisplayName.format(a, sub.name) + "」当前已停用")
                            .setMessage(
                                    "这条观看历史来自已停用的订阅源「" + SourceDisplayName.format(a, sub.name) + "」。可直接重新启用来源并继续播放，或从其他已启用片源查找。")
                            .setPositiveButton(
                                    "启用来源",
                                    (d, w) -> {
                                        try {
                                            a.multiSourceStore.setSubscriptionEnabled(sub.id, true);
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built, false, 0, 0, "已重新启用「" + SourceDisplayName.format(a, sub.name) + "」");
                                            Cms.Site target =
                                                    findSiteByKey(a.config, targetStableKey);
                                            if (target != null && a.available(target)) {
                                                openHistoryOnSite(a, e, target);
                                            }
                                        } catch (Exception err) {
                                            a.notice("启用来源失败：" + a.message(err));
                                        }
                                    })
                            .setNeutralButton(
                                    "选择其他来源",
                                    (d, w) -> {
                                        if (e.title != null && !e.title.trim().isEmpty()) {
                                            a.openSearch(e.title);
                                        }
                                    })
                            .setNegativeButton("保留记录", null)
                            .show();
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE
                        && res.subscription != null) {
                    final TvMultiSourceStore.SubscriptionRecord sub = res.subscription;
                    final String rawKey = res.rawSiteKey;
                    final String targetStableKey = res.stableSiteKey;
                    new AppDialog.Builder(a)
                            .setTitle("线路「" + SourceDisplayName.format(a, res.siteName) + "」已停用")
                            .setMessage("该历史记录对应的线路已单独停用。可重新启用该线路并继续观看，或从其他来源搜索。")
                            .setPositiveButton(
                                    "启用线路",
                                    (d, w) -> {
                                        try {
                                            a.multiSourceStore.setSiteDisabled(
                                                    sub.id, rawKey, false);
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built,
                                                    false,
                                                    0,
                                                    0,
                                                    "已重新启用线路「" + SourceDisplayName.format(a, res.siteName) + "」");
                                            Cms.Site target =
                                                    findSiteByKey(a.config, targetStableKey);
                                            if (target != null && a.available(target)) {
                                                openHistoryOnSite(a, e, target);
                                            }
                                        } catch (Exception err) {
                                            a.notice("启用线路失败：" + a.message(err));
                                        }
                                    })
                            .setNeutralButton(
                                    "选择其他来源",
                                    (d, w) -> {
                                        if (e.title != null && !e.title.trim().isEmpty()) {
                                            a.openSearch(e.title);
                                        }
                                    })
                            .setNegativeButton("保留记录", null)
                            .show();
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS
                        && !res.candidates.isEmpty()) {
                    String[] labels = new String[res.candidates.size()];
                    for (int i = 0; i < res.candidates.size(); i++) {
                        TvMultiSourceStore.SiteResolution.Candidate c = res.candidates.get(i);
                        labels[i] =
                                c.subscription.name
                                        + " · "
                                        + c.siteName
                                        + (c.subscription.enabled ? "" : "（已停用）");
                    }
                    new AppDialog.Builder(a)
                            .setTitle("选择该历史记录的来源")
                            .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
                            .setItems(
                                    labels,
                                    (d, idx) -> {
                                        TvMultiSourceStore.SiteResolution.Candidate pick =
                                                res.candidates.get(idx);
                                        try {
                                            if (!pick.subscription.enabled) {
                                                a.multiSourceStore.setSubscriptionEnabled(
                                                        pick.subscription.id, true);
                                            }
                                            if (pick.siteDisabled) {
                                                a.multiSourceStore.setSiteDisabled(
                                                        pick.subscription.id,
                                                        pick.rawSiteKey,
                                                        false);
                                            }
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built, false, 0, 0, "");
                                            Cms.Site target =
                                                    findSiteByKey(a.config, pick.stableSiteKey);
                                            if (target != null && a.available(target)) {
                                                openHistoryOnSite(a, e, target);
                                            }
                                        } catch (Exception err) {
                                            a.notice("打开来源失败：" + a.message(err));
                                        }
                                    })
                            .setNegativeButton("保留记录", null)
                            .show();
                    return;
                }
            }
        }
        if (a.config == null) {
            String origin = a.prefs != null ? a.prefs.getString(Prefs.ORIGIN, "") : "";
            if (origin != null && !origin.trim().isEmpty()) {
                a.toast("正在加载片源配置，请稍后再点击继续观看");
            } else {
                a.notice("当前尚未导入片源配置，导入片源后即可继续观看该历史记录。");
            }
            return;
        }
        Cms.Site site = findSiteByKey(a.config, e.site);
        if (site == null || !a.available(site)) {
            if (e.title != null
                    && !e.title.trim().isEmpty()
                    && hasAlternativeHistorySources(a, e.site)) {
                resumeHistoryFromAlternativeSources(a, e, e.site, "原片源不在当前订阅中", false);
                return;
            }
            if (e.title != null && !e.title.trim().isEmpty()) {
                new AppDialog.Builder(a)
                        .setTitle("原片源不在当前订阅中")
                        .setMessage("这条观看记录来自其他设备或旧订阅源，是否在当前片库中全网搜索「" + e.title + "」？")
                        .setPositiveButton("全网搜索", (d, w) -> a.openSearch(e.title))
                        .setNegativeButton("保留记录", null)
                        .show();
                return;
            }
            a.notice("这条记录的来源已不可用，记录仍保留在本机。");
            return;
        }
        openHistoryOnSite(a, e, site);
    }

    private static Cms.Site resolvePreferredHistorySite(MainActivity a, WatchHistory.Entry e) {
        if (a == null || e == null || a.config == null) return null;
        if (a.isTvDevice()
                && a.multiSourceStore != null
                && a.configStore != null
                && !a.privateMode) {
            try {
                TvMultiSourceStore.State msState = a.multiSourceStore.readState();
                if (msState.initialized) {
                    ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                    TvMultiSourceStore.SiteResolution res =
                            a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib);
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED
                            && res.activeSite != null
                            && a.available(res.activeSite)) {
                        return res.activeSite;
                    }
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION
                            || res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE
                            || res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS) {
                        return null;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        Cms.Site direct = findSiteByKey(a.config, e.site);
        return (direct != null && a.available(direct)) ? direct : null;
    }

    static void prefetchHistoryEntry(MainActivity a, WatchHistory.Entry e) {
        if (a == null || e == null || a.privateMode || "live".equals(e.site)) return;
        Cms.Site site = resolvePreferredHistorySite(a, e);
        if (site == null) return;
        String id =
                (e.id == null
                                        || e.id.trim().isEmpty()
                                        || "0".equals(e.id.trim())
                                        || "1".equals(e.id.trim()))
                                && e.shareUrl != null
                                && !e.shareUrl.trim().isEmpty()
                        ? e.shareUrl.trim()
                        : e.id;
        if (id == null || id.trim().isEmpty() || "0".equals(id.trim()) || "1".equals(id.trim())) {
            return;
        }
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = e.title == null ? "" : e.title;
        v.poster = e.poster == null ? "" : e.poster;
        SourceController.prefetchDetail(a, site, v);
    }

    /**
     * Direct-to-player resume used by Home TV's "未完待续" shelf: resolves the saved site & episode
     * behind an immediate loading overlay and launches fullscreen playback at {@code e.resume()},
     * failing over to alternative sources if the original link expired.
     */
    private static Cms.Site findSiteByKey(Cms.Config cfg, String key) {
        if (cfg == null || key == null) return null;
        for (Cms.Site s : cfg.sites) {
            if (s != null && key.equals(s.key)) return s;
        }
        return null;
    }

    private static void openHistoryOnSite(MainActivity a, WatchHistory.Entry e, Cms.Site selected) {
        WatchHistory.Entry forwarded = WatchHistory.cloneEntry(e);
        if (forwarded != null
                && selected != null
                && selected.key != null
                && !selected.key.isEmpty()) {
            if (!selected.key.equals(e.site) && e.id != null && !e.id.isEmpty()) {
                a.pendingHistoryMigration =
                        new WatchHistory.PendingMigration(e.key(), selected.key, e.id);
            }
            forwarded.site = selected.key;
        }
        a.historyFallbackBookmark = forwarded;
        a.historyFallbackInFlight = false;
        Cms.Video listing = new Cms.Video();
        listing.id =
                (e.id == null
                                        || e.id.trim().isEmpty()
                                        || "0".equals(e.id.trim())
                                        || "1".equals(e.id.trim()))
                                && e.shareUrl != null
                                && !e.shareUrl.trim().isEmpty()
                        ? e.shareUrl.trim()
                        : e.id;
        listing.title = e.title;
        listing.poster = e.poster;
        a.open(new MainActivity.Screen(() -> a.detail(selected, listing)), true);
    }

    private interface HistoryDetailResult {
        void accept(Cms.Video detail);
    }

    private static final class AltHistoryHit {
        final Cms.Site site;
        final Cms.Video video;
        final int score;

        AltHistoryHit(Cms.Site site, Cms.Video video, int score) {
            this.site = site;
            this.video = video;
            this.score = score;
        }
    }

    static void resumeHistoryFromAlternativeSources(
            final MainActivity a,
            final WatchHistory.Entry rawBookmark,
            final String failedSiteKey,
            final String reason,
            final boolean replaceCurrentScreen) {
        if (a == null || rawBookmark == null || a.isFinishing()) return;
        final WatchHistory.Entry bookmark = WatchHistory.cloneEntry(rawBookmark);
        final String title = bookmark.title == null ? "" : bookmark.title.trim();
        if (title.isEmpty()) {
            a.historyFallbackInFlight = false;
            a.notice("该观看记录缺少片名，无法自动匹配其他片源。");
            return;
        }
        final Cms.Video work = new Cms.Video();
        work.title = title;
        final List<Cms.Site> candidates = collectAlternativeHistorySites(a, failedSiteKey);
        if (candidates.isEmpty()) {
            a.historyFallbackInFlight = false;
            new AppDialog.Builder(a)
                    .setTitle("原片源暂不可用")
                    .setMessage(reason + "，当前没有其他可用片源可自动切换，是否前往全网搜索「" + title + "」？")
                    .setPositiveButton("全网搜索", (d, w) -> a.openSearch(title))
                    .setNegativeButton("保留记录", null)
                    .show();
            return;
        }

        a.historyFallbackInFlight = true;
        final TvSearchContext ctx = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final int ticket = a.generation;
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean resolvedOk =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final SearchCoordinator[] coordRef = new SearchCoordinator[1];

        final TextView statusText =
                a.text(
                        reason + "，正在从其他 " + candidates.size() + " 个片源自动匹配《" + title + "》…",
                        14.5f,
                        MainActivity.WHITE);
        statusText.setLineSpacing(a.dp(4), 1f);
        final AppDialog progressDialog =
                new AppDialog.Builder(a)
                        .setTitle("自动切换可用片源")
                        .setView(statusText)
                        .setNegativeButton(
                                "取消",
                                (d, w) -> {
                                    cancelled.set(true);
                                    a.historyFallbackInFlight = false;
                                    if (coordRef[0] != null) coordRef[0].close();
                                })
                        .create();
        progressDialog.setOnDismissListener(
                d -> {
                    cancelled.set(true);
                    a.historyFallbackInFlight = false;
                    if (coordRef[0] != null) coordRef[0].close();
                });
        progressDialog.show();

        final List<AltHistoryHit> hits = new ArrayList<>();
        final int[] finishedCount = {0};
        final boolean[] detailChecking = {false};
        final Runnable[] tryNextHitRef = new Runnable[1];

        final Runnable handleAllExhausted =
                () -> {
                    if (cancelled.get() || resolvedOk.get() || a.isFinishing()) return;
                    a.historyFallbackInFlight = false;
                    if (coordRef[0] != null) coordRef[0].close();
                    if (progressDialog.isShowing()) progressDialog.dismiss();
                    new AppDialog.Builder(a)
                            .setTitle("未找到可直接续播的备用源")
                            .setMessage("已尝试当前订阅中的其他片源，暂未匹配到《" + title + "》的可播剧集。是否打开全网搜索手动挑选？")
                            .setPositiveButton("全网搜索", (d, w) -> a.openSearch(title))
                            .setNegativeButton("保留记录", null)
                            .show();
                };

        tryNextHitRef[0] =
                () -> {
                    if (cancelled.get()
                            || resolvedOk.get()
                            || detailChecking[0]
                            || a.isFinishing()
                            || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
                        return;
                    }
                    if (hits.isEmpty()) {
                        if (finishedCount[0] >= candidates.size()) handleAllExhausted.run();
                        return;
                    }
                    detailChecking[0] = true;
                    final AltHistoryHit hit = hits.remove(0);
                    statusText.setText("已匹配到「" + SourceDisplayName.format(a, hit.site.name) + "」，正在拉取剧集并恢复上次进度…");
                    final HistoryDetailResult verifyDetail =
                            detail -> {
                                detailChecking[0] = false;
                                if (cancelled.get() || resolvedOk.get() || a.isFinishing()) return;
                                if (ticket != a.generation
                                        || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
                                    progressDialog.dismiss();
                                    return;
                                }
                                boolean sameWork = TvDetailHost.detailMatchesListing(hit.video, detail)
                                        && TvDetailHost.sameEdition(work, detail);
                                final Cms.Video readyVideo = sameWork ? detail : null;
                                final HistoryResumeMatcher.EpisodeMatch matched = sameWork
                                        ? HistoryResumeMatcher.matchAlternativeEpisode(detail, bookmark)
                                        : null;
                                if (readyVideo != null && matched != null) {
                                    if (readyVideo.poster == null || readyVideo.poster.isEmpty()) {
                                        readyVideo.poster = hit.video.poster == null
                                                || hit.video.poster.isEmpty()
                                                ? bookmark.poster : hit.video.poster;
                                    }
                                    resolvedOk.set(true);
                                    if (coordRef[0] != null) coordRef[0].close();
                                    if (progressDialog.isShowing()) {
                                        progressDialog.dismiss();
                                    }
                                    int resumePos = bookmark.resume();
                                    String oldKey = bookmark.key();
                                    WatchHistory.PendingMigration migration =
                                            new WatchHistory.PendingMigration(
                                                    oldKey,
                                                    hit.site.key,
                                                    readyVideo.id);
                                    a.pendingHistoryMigration =
                                            migration.matchesTarget(
                                                            hit.site.key, readyVideo.id)
                                                    ? migration
                                                    : null;
                                    a.historyFallbackBookmark = null;
                                    a.resumeAt = resumePos;
                                    if (replaceCurrentScreen
                                            && a.current != null
                                            && !a.current.player) {
                                        a.open(
                                                new MainActivity.Screen(
                                                        () ->
                                                                a.detail(
                                                                        hit.site,
                                                                        readyVideo,
                                                                        readyVideo)),
                                                false);
                                    } else if (a.current == null || !a.current.player) {
                                        a.open(
                                                new MainActivity.Screen(
                                                        () ->
                                                                a.detail(
                                                                        hit.site,
                                                                        readyVideo,
                                                                        readyVideo)),
                                                true);
                                    }
                                    String epHint =
                                            matched.episode.name != null
                                                            && !matched.episode
                                                                    .name
                                                                    .trim()
                                                                    .isEmpty()
                                                    ? " · "
                                                            + matched.episode.name
                                                                    .trim()
                                                    : "";
                                    String posHint =
                                            resumePos > 0
                                                    ? "（续播 "
                                                            + PlaybackController
                                                                    .formatTime(
                                                                            resumePos)
                                                            + "）"
                                                    : "";
                                    a.toast(
                                            "原源已失效，已自动切换至「"
                                                    + hit.site.name
                                                    + "」"
                                                    + epHint
                                                    + posHint);
                                    a.resolvePlayer(
                                            hit.site,
                                            readyVideo,
                                            matched.line,
                                            matched.episode);
                                } else {
                                    a.ui.post(tryNextHitRef[0]);
                                }
                            };
                    if (HistoryResumeMatcher.matchAlternativeEpisode(hit.video, bookmark) != null) {
                        verifyDetail.accept(hit.video);
                    } else {
                        a.loadDetail(hit.site, hit.video.id, verifyDetail::accept,
                                error -> verifyDetail.accept(null));
                    }
                };

        int maxConc = Math.max(2, Math.min(4, a.prefs.getInt(Prefs.SEARCH_THREADS, 8)));
        SearchCoordinator.configureThreads(a.prefs.getInt(Prefs.SEARCH_THREADS, 8));
        long requestMs = TvDetailHost.cardSearchRequestMs(a, candidates.size());
        SearchCoordinator coordinator =
                new SearchCoordinator(
                        (site, q) -> TvDetailHost.searchCardMatches(a, ctx, site, work, q),
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            if (cancelled.get() || resolvedOk.get() || a.isFinishing())
                                                return;
                                            if (ticket != a.generation || !ctx.matches(
                                                    a.config, a.privateMode, a.engineEpoch)) {
                                                progressDialog.dismiss();
                                                return;
                                            }
                                            finishedCount[0]++;
                                            for (Cms.Video candidate : videos) {
                                                hits.add(new AltHistoryHit(site, candidate,
                                                        HistoryResumeMatcher.scoreTitleMatch(
                                                                bookmark, candidate)));
                                            }
                                            java.util.Collections.sort(hits, (x, y) -> Integer.compare(y.score, x.score));
                                            if (!detailChecking[0]) {
                                                statusText.setText(
                                                        "正在匹配《" + title + "》其他片源（"
                                                        + finishedCount[0] + "/" + candidates.size()
                                                        + "）…");
                                                tryNextHitRef[0].run();
                                            }
                                        }),
                        requestMs,
                        SearchCoordinator.computeSessionTimeoutMs(candidates.size(), requestMs, maxConc),
                        8, maxConc);
        coordRef[0] = coordinator;
        coordinator.start(candidates, title);
    }

    static void playBookmark(
            MainActivity a, Cms.Site site, Cms.Video video, WatchHistory.Entry bookmark) {
        HistoryResumeMatcher.EpisodeMatch matched =
                HistoryResumeMatcher.matchEpisode(video, bookmark);
        if (matched == null) {
            a.notice("上次的线路或集数已变更，请在下方重新选集。");
            return;
        }
        WatchHistory.Entry forwarded = WatchHistory.cloneEntry(bookmark);
        if (forwarded != null && site != null && site.key != null && !site.key.isEmpty()) {
            if (bookmark.site != null
                    && !site.key.equals(bookmark.site)
                    && bookmark.id != null
                    && !bookmark.id.isEmpty()
                    && a.pendingHistoryMigration == null) {
                a.pendingHistoryMigration =
                        new WatchHistory.PendingMigration(bookmark.key(), site.key, bookmark.id);
            }
            forwarded.site = site.key;
        }
        a.historyFallbackBookmark = forwarded;
        a.historyFallbackInFlight = false;
        a.resumeAt = bookmark.resume();
        a.resolvePlayer(site, video, matched.line, matched.episode);
    }


    static void invalidateTvHistoryHost(MainActivity a) {
        TvHistoryPage.invalidateTvHistoryHost(a);
    }

    static void prewarmTvHistoryThemeAsync(MainActivity a) {
        TvHistoryPage.prewarmTvHistoryThemeAsync(a);
    }

    static void prewarmTvHistoryOnIdle(MainActivity a) {
        TvHistoryPage.prewarmTvHistoryOnIdle(a);
    }

    static void historyPage(MainActivity a) {
        TvHistoryPage.historyPage(a);
    }

    static String historyEntriesFingerprint(List<WatchHistory.Entry> entries) {
        return TvHistoryPage.historyEntriesFingerprint(entries);
    }
}
