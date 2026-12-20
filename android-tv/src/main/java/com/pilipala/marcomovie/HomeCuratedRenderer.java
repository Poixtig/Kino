package com.pilipala.marcomovie;

import com.poixtig.kino.ui.KinoHeroAmbientPlaceholderView;
import com.poixtig.kino.ui.KinoHeroBackdropStageView;
import com.poixtig.kino.ui.KinoHeroCoverImageView;
import com.poixtig.kino.ui.KinoHeroFeatherScrimView;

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

import java.util.*;

/**
 * TV Curated Home hero carousel, backdrop stage, ambient preview, and horizontal shelf renderer
 * extracted from {@link HomeScreen}.
 */
final class HomeCuratedRenderer {
    private static final java.util.regex.Pattern RX_TAG_TOKENS = java.util.regex.Pattern.compile("[,，、/|;；\\s]+");
    private final HomeScreen host;
    private final MainActivity a;

    HomeCuratedRenderer(HomeScreen host) {
        this.host = host;
        this.a = host.a;
    }

    void renderCuratedSection(final TvCuratedHome.Catalog catalog) {
        if (host.curatedHost == null || catalog == null) return;
        cancelHeroPreview();
        host.pendingColdMovieShelf = null;
        host.curatedHost.removeAllViews();
        host.curatedHeroBtn = null;
        host.curatedHeroHeightPx = 0;
        host.heroEyebrowView = null;
        host.heroArtisticTitle = null;
        host.heroMetaRow = null;
        host.heroMetaTv = null;
        host.heroScorePill = null;
        host.heroDescTv = null;
        host.heroDotsRow = null;
        host.heroSwipeHint = null;
        host.heroSyncLeftEdge = null;
        host.activeHeroList = null;
        host.activeHeroDisplayKey = "";
        host.heroPreviewActive = false;
        host.curatedHistoryCards.clear();
        host.curatedDramaCards.clear();
        host.curatedMovieCards.clear();
        host.curatedAnimeCards.clear();
        host.curatedVarietyCards.clear();
        host.curatedFirstShelfHost = null;

        boolean showHero = TvHomeSections.isVisible(a, TvHomeSections.ID_HERO);
        boolean showMovies = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_MOVIES);
        boolean showAnime = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_ANIME);
        boolean showVariety = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_VARIETY);

        if (showHero && !catalog.hero.isEmpty()) {
            if (host.curatedHeroIndex < 0 || host.curatedHeroIndex >= catalog.hero.size()) {
                host.curatedHeroIndex = 0;
            }
            View heroView = buildCuratedHeroCard(catalog.hero);
            int heroH = heroItemHeightPx();
            host.curatedHost.addView(heroView, new LinearLayout.LayoutParams(-1, heroH));
            a.gap(host.curatedHost, host.fullBleedTvHero ? 4 : 20);
        } else {
            detachBackdropStageFromRoot();
            if (host.fullBleedTvHero && host.tvHeroHiddenTopPadDp > 0) {
                a.gap(host.curatedHost, host.tvHeroHiddenTopPadDp);
            }
        }
        host.curatedFirstShelfHost = a.vertical();
        host.curatedFirstShelfHost.setTag("home-curated-first-shelf-host");
        host.curatedFirstShelfHost.setBackground(null);
        host.curatedFirstShelfHost.setClipChildren(false);
        host.curatedFirstShelfHost.setClipToPadding(false);
        host.curatedHost.addView(host.curatedFirstShelfHost, new LinearLayout.LayoutParams(-1, -2));
        renderCuratedFirstShelfRow(catalog.hotDramas);
        if (host.curatedFirstShelfHost.getChildCount() > 0) {
            a.gap(host.curatedHost, 18);
        }
        if (showMovies && !catalog.hotMovies.isEmpty()) {
            // The regular hero and the first playable shelf are fully wired on the initial frame.
            // Hold only a physically below-fold row. Reserve its space; a fast Down key
            // installs the actual focus targets synchronously before following the remote link.
            int minAbovePx =
                    (showHero ? heroItemHeightPx() : 0)
                            + a.dp(Math.max(122, Math.min(156, host.posterWidth)) * 1.46f);
            boolean defer =
                    deferStartupMovieShelf(
                            a.startupContentAt == 0 && !a.layoutReady,
                            host.curatedHeroBtn != null && !host.curatedDramaCards.isEmpty(),
                            minAbovePx,
                            a.windowHeight(),
                            a.current == null ? null : a.current.focus);
            if (defer) {
                LinearLayout slot = a.vertical();
                slot.setClipChildren(false);
                slot.setClipToPadding(false);
                slot.setMinimumHeight(a.dp(Math.max(122, Math.min(156, host.posterWidth)) * 1.46f + 84));
                host.curatedHost.addView(slot, new LinearLayout.LayoutParams(-1, -2));
                Runnable fill =
                        () -> {
                            slot.setMinimumHeight(0);
                            buildCuratedShelf(
                                    slot,
                                    "热门电影",
                                    "home-curated-movie",
                                    catalog.hotMovies,
                                    host.curatedMovieCards,
                                    false);
                            host.wireNavigation();
                        };
                host.pendingColdMovieShelf = fill;
                afterFirstDraw(
                        slot,
                        () -> {
                            if (host.pendingColdMovieShelf == fill) completeColdMovieShelf();
                        });
            } else {
                buildCuratedShelf(
                        host.curatedHost,
                        "热门电影",
                        "home-curated-movie",
                        catalog.hotMovies,
                        host.curatedMovieCards,
                        false);
            }
            a.gap(host.curatedHost, 22);
        }
        if (showAnime && catalog.hotAnime != null && !catalog.hotAnime.isEmpty()) {
            buildCuratedShelf(
                    host.curatedHost,
                    "热门动漫",
                    "home-curated-anime",
                    catalog.hotAnime,
                    host.curatedAnimeCards,
                    false);
            a.gap(host.curatedHost, 22);
        }
        if (showVariety && catalog.hotVariety != null && !catalog.hotVariety.isEmpty()) {
            buildCuratedShelf(
                    host.curatedHost,
                    "热门综艺",
                    "home-curated-variety",
                    catalog.hotVariety,
                    host.curatedVarietyCards,
                    false);
            a.gap(host.curatedHost, 22);
        }
        int sy = a.scroll != null ? a.scroll.getScrollY() : 0;
        syncBackdropScrollState(sy);
        if (host.ambient != null) {
            host.ambient.setScrollReveal(HomeAmbient.computeScrollReveal(sy, host.curatedHeroHeightPx));
        }
    }

    private void afterFirstDraw(View host, Runnable task) {
        host.getViewTreeObserver()
                .addOnDrawListener(
                        new android.view.ViewTreeObserver.OnDrawListener() {
                            boolean posted;

                            @Override
                            public void onDraw() {
                                if (posted) return;
                                posted = true;
                                android.view.ViewTreeObserver tree = host.getViewTreeObserver();
                                a.ui.post(
                                        () -> {
                                            if (tree.isAlive()) tree.removeOnDrawListener(this);
                                            task.run();
                                        });
                            }
                        });
    }

    static int initialDramaCards(int count, boolean initialHero, int viewportWidth, int cardWidth) {
        if (!initialHero || viewportWidth <= 0 || cardWidth <= 0) return count;
        // The full display width overestimates a split shelf; artwork alone underestimates
        // its card pitch. One extra real card keeps even a partially exposed edge populated.
        int visible = (viewportWidth + cardWidth - 1) / cardWidth;
        return Math.min(count, visible + 1);
    }

    private interface ShelfCardBuilder {
        void append(int index);
    }

    static boolean deferStartupMovieShelf(
            boolean cold,
            boolean firstRowPresent,
            int abovePx,
            int viewportHeight,
            String savedFocus) {
        return cold
                && firstRowPresent
                && viewportHeight > 0
                && abovePx >= viewportHeight
                && (savedFocus == null || savedFocus.equals("home-curated-hero-play"));
    }

    private int heroItemHeightPx() {
        return host.curatedHeroHeightPx > 0 ? host.curatedHeroHeightPx : a.dp(256);
    }

    void completeColdMovieShelf() {
        if (host.pendingColdMovieShelf == null
                || !host.active()
                || a.current == null
                || a.current.retainedHome != host
                || !a.current.home) return;
        Runnable fill = host.pendingColdMovieShelf;
        host.pendingColdMovieShelf = null;
        fill.run();
    }

    static List<WatchHistory.Entry> selectCuratedRecentHistory(
            List<WatchHistory.Entry> all, boolean privateMode) {
        return selectCuratedRecentHistory(all, privateMode, 2);
    }

    static List<WatchHistory.Entry> selectCuratedRecentHistory(
            List<WatchHistory.Entry> all, boolean privateMode, int maxCount) {
        if (privateMode || all == null || all.isEmpty() || maxCount <= 0) {
            return java.util.Collections.emptyList();
        }
        int cap = Math.min(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, maxCount);
        List<WatchHistory.Entry> picked = new ArrayList<>(Math.min(cap, all.size()));
        for (WatchHistory.Entry e : all) {
            if (e == null || e.title == null || e.title.trim().isEmpty()) continue;
            picked.add(e);
            if (picked.size() >= cap) break;
        }
        return picked;
    }

    static String formatCuratedHistoryBadge(WatchHistory.Entry e) {
        if (e == null) return "";
        String ep = e.episode == null ? "" : e.episode.trim();
        if (!ep.isEmpty() && !ep.equalsIgnoreCase(e.title == null ? "" : e.title.trim())) {
            if (ep.length() > 10) {
                int epNum = TvSeriesScraper.extractEpisodeNumber(ep);
                if (epNum > 0) {
                    return "▶ 第" + (epNum < 10 ? "0" + epNum : String.valueOf(epNum)) + "集";
                }
            }
            return "▶ " + ep;
        }
        if (e.complete()) return "▶ 已看完";
        if (e.position > 0) return "▶ " + PlaybackController.formatTime(e.position);
        return "▶ 续播";
    }

    static String buildCuratedHistorySignature(List<WatchHistory.Entry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, entries.size());
        for (int i = 0; i < limit; i++) {
            WatchHistory.Entry e = entries.get(i);
            if (e == null) continue;
            sb.append(e.site == null ? "" : e.site)
                    .append('|')
                    .append(e.id == null ? "" : e.id)
                    .append('|')
                    .append(e.episode == null ? "" : e.episode)
                    .append('|')
                    .append(e.position)
                    .append('|')
                    .append(e.duration)
                    .append('|')
                    .append(e.poster == null ? "" : e.poster)
                    .append(';');
        }
        return sb.toString();
    }

    void renderCuratedFirstShelfRow(List<Cms.Video> hotDramas) {
        if (host.curatedFirstShelfHost == null) return;
        host.curatedFirstShelfHost.removeAllViews();
        host.curatedHistoryCards.clear();
        host.curatedDramaCards.clear();

        boolean showHistory = TvHomeSections.isVisible(a, TvHomeSections.ID_CONTINUE_WATCHING);
        boolean showDramas = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_DRAMAS);
        boolean hasDramas = showDramas && hotDramas != null && !hotDramas.isEmpty();
        boolean expandHistoryFullRow =
                TvHomeSections.shouldExpandContinueWatchingFullRow(
                        showHistory, showDramas, hasDramas);
        int maxHistoryCards = TvHomeSections.maxContinueWatchingCards(expandHistoryFullRow);
        List<WatchHistory.Entry> recent =
                showHistory
                        ? selectCuratedRecentHistory(
                                a.watchHistory(), a.privateMode, maxHistoryCards)
                        : java.util.Collections.emptyList();
        host.lastCuratedHistorySig =
                (expandHistoryFullRow ? "F:" : "S:") + buildCuratedHistorySignature(recent);

        if (recent.isEmpty()) {
            if (hasDramas) {
                buildCuratedShelf(
                        host.curatedFirstShelfHost,
                        "近期热剧",
                        "home-curated-drama",
                        hotDramas,
                        host.curatedDramaCards,
                        true,
                        false);
            }
            return;
        }

        if (!hasDramas) {
            buildCuratedHistoryShelfBlock(host.curatedFirstShelfHost, recent, true);
            return;
        }

        LinearLayout splitRow = a.row();
        splitRow.setTag("home-curated-first-split");
        splitRow.setClipChildren(false);
        splitRow.setClipToPadding(false);
        splitRow.setGravity(Gravity.TOP);

        LinearLayout historyCol = a.vertical();
        historyCol.setClipChildren(false);
        historyCol.setClipToPadding(false);
        buildCuratedHistoryShelfBlock(historyCol, recent, false);
        splitRow.addView(historyCol, new LinearLayout.LayoutParams(-2, -2));

        int cardW = Math.max(122, Math.min(156, host.posterWidth));
        LinearLayout dividerCol = a.vertical();
        dividerCol.setGravity(Gravity.CENTER_HORIZONTAL);
        View dividerLine = new View(a);
        dividerLine.setBackgroundColor(0x26ffffff);
        LinearLayout.LayoutParams divLp =
                new LinearLayout.LayoutParams(
                        Math.max(1, a.dp(1)), a.dp(Math.round(cardW * 1.46f * 0.72f)));
        divLp.topMargin = a.dp(50);
        divLp.leftMargin = a.dp(8);
        divLp.rightMargin = a.dp(10);
        dividerCol.addView(dividerLine, divLp);
        splitRow.addView(dividerCol, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout dramaCol = a.vertical();
        dramaCol.setClipChildren(true);
        dramaCol.setClipToPadding(true);
        buildCuratedShelf(
                dramaCol, "近期热剧", "home-curated-drama", hotDramas, host.curatedDramaCards, true, true);
        splitRow.addView(dramaCol, new LinearLayout.LayoutParams(0, -2, 1f));

        host.curatedFirstShelfHost.addView(splitRow, new LinearLayout.LayoutParams(-1, -2));
    }

    private void buildCuratedHistoryShelfBlock(
            LinearLayout parent, List<WatchHistory.Entry> entries, boolean standalone) {
        if (entries == null || entries.isEmpty()) return;
        LinearLayout header = a.row();
        header.setMinimumHeight(a.dp(26));
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (host.fullBleedTvHero) {
            header.setPadding(host.tvContentLeftPadPx, 0, standalone ? host.tvContentRightPadPx : a.dp(6), 0);
        }
        TextView h = a.text(HomeScreen.CURATED_HISTORY_SHELF_TITLE, 18.5f, MainActivity.WHITE);
        h.setTypeface(null, Typeface.BOLD);
        host.single(h);
        header.addView(h);
        if (entries.size() >= 2 || standalone) {
            TextView sub = a.text("  ·  直达上次进度", 12f, 0x99ebebf5);
            host.single(sub);
            header.addView(sub);
        }
        parent.addView(header, new LinearLayout.LayoutParams(-2, -2));
        a.gap(parent, 10);

        LinearLayout strip = a.row();
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        final int leftPad = host.fullBleedTvHero ? host.tvContentLeftPadPx : a.dp(2);
        int rightPad = standalone ? (host.fullBleedTvHero ? host.tvContentRightPadPx : a.dp(12)) : a.dp(10);
        strip.setPadding(leftPad, a.dp(8), rightPad, a.dp(10));
        final HomeScreen.CuratedShelfViewport fullRowHsv;
        final int[] plannedScrollX = new int[] {0};
        final MotionSpring shelfScrollSpring = new MotionSpring(0f, 18.5f, 0.35f);
        final MotionLoop.Step[] shelfScrollStep = new MotionLoop.Step[1];
        if (standalone) {
            fullRowHsv =
                    new HomeScreen.CuratedShelfViewport(a) {
                        @Override
                        protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
                            return 0;
                        }
                    };
            fullRowHsv.setTag("home-curated-history-fullrow-scroll");
            fullRowHsv.setHorizontalScrollBarEnabled(false);
            fullRowHsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            fullRowHsv.setClipChildren(false);
            fullRowHsv.setClipToPadding(false);
            fullRowHsv.setFocusable(false);
            fullRowHsv.holdPosition =
                    () -> {
                        if (shelfScrollStep[0] != null) {
                            MotionLoop.remove(shelfScrollStep[0]);
                            shelfScrollStep[0] = null;
                        }
                        plannedScrollX[0] = fullRowHsv.getScrollX();
                        shelfScrollSpring.snap(plannedScrollX[0]);
                    };
            strip.addOnAttachStateChangeListener(
                    new View.OnAttachStateChangeListener() {
                        @Override
                        public void onViewAttachedToWindow(View v) {}

                        @Override
                        public void onViewDetachedFromWindow(View v) {
                            if (shelfScrollStep[0] != null) {
                                MotionLoop.remove(shelfScrollStep[0]);
                                shelfScrollStep[0] = null;
                            }
                        }
                    });
            fullRowHsv.addView(strip, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
            parent.addView(fullRowHsv, new LinearLayout.LayoutParams(-1, -2));
        } else {
            fullRowHsv = null;
            parent.addView(strip, new LinearLayout.LayoutParams(-2, -2));
        }

        int cardW = Math.max(122, Math.min(156, host.posterWidth));
        int cardH = a.dp(cardW * 1.46f);
        int radiusPx = a.dp(12);
        int count =
                standalone
                        ? Math.min(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, entries.size())
                        : Math.min(2, entries.size());
        for (int i = 0; i < count; i++) {
            final WatchHistory.Entry entry = entries.get(i);
            LinearLayout card = a.vertical();
            TvV17PosterCard.padHomePoster(a, card, a.dp(cardW), cardH);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setClipChildren(false);
            card.setClipToPadding(false);

            FrameLayout artWrap = new FrameLayout(a);
            artWrap.setBackground(
                    TvV17Surface.rounded(
                            0xff252c35, radiusPx, android.graphics.Color.TRANSPARENT, 0));
            artWrap.setClipToOutline(true);

            ImageView art = host.new AmbientPoster();
            TvV17PosterCard.artwork(a, art);
            artWrap.addView(art, new FrameLayout.LayoutParams(a.dp(cardW), cardH));
            a.poster(entry.poster, art);

            // Subtle dark bottom scrim + sleek episode / timestamp pill + 3dp resume progress bar
            View bottomScrim = new View(a);
            GradientDrawable scrimBg =
                    new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[] {0x000b0e14, 0x940b0e14, 0xde0b0e14});
            bottomScrim.setBackground(scrimBg);
            FrameLayout.LayoutParams scrimLp =
                    new FrameLayout.LayoutParams(-1, a.dp(56), Gravity.BOTTOM);
            artWrap.addView(bottomScrim, scrimLp);

            TextView badge = a.text(formatCuratedHistoryBadge(entry), 10.5f, 0xfff5f5f7);
            badge.setTypeface(null, Typeface.BOLD);
            host.single(badge);
            badge.setIncludeFontPadding(false);
            badge.setPadding(a.dp(7), a.dp(3), a.dp(7), a.dp(3));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(0xb810141c);
            badgeBg.setCornerRadius(a.dp(6));
            badgeBg.setStroke(Math.max(1, a.dp(0.8f)), 0x38ffffff);
            badge.setBackground(badgeBg);
            FrameLayout.LayoutParams badgeLp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            badgeLp.leftMargin = a.dp(8);
            badgeLp.rightMargin = a.dp(8);
            badgeLp.bottomMargin = a.dp(10);
            artWrap.addView(badge, badgeLp);

            float progressRatio =
                    entry.complete()
                            ? 1f
                            : (entry.duration > 0
                                    ? Math.max(
                                            0.06f,
                                            Math.min(1f, entry.position / (float) entry.duration))
                                    : (entry.position > 0 ? 0.25f : 0f));
            if (progressRatio > 0f) {
                FrameLayout track = new FrameLayout(a);
                track.setBackgroundColor(0x40ffffff);
                View fill = new View(a);
                fill.setBackgroundColor(0xfff5f5f7);
                int fillWidth = Math.max(a.dp(8), Math.round(a.dp(cardW) * progressRatio));
                track.addView(fill, new FrameLayout.LayoutParams(fillWidth, -1));
                FrameLayout.LayoutParams trackLp =
                        new FrameLayout.LayoutParams(-1, Math.max(2, a.dp(3)), Gravity.BOTTOM);
                artWrap.addView(track, trackLp);
            }

            card.addView(artWrap, new LinearLayout.LayoutParams(a.dp(cardW), cardH));

            TextView name = a.text(entry.title == null ? "" : entry.title, 13f, 0xffd0d4df);
            host.single(name);
            name.setPadding(a.dp(2), a.dp(7), a.dp(2), 0);
            card.addView(name, new LinearLayout.LayoutParams(-1, a.dp(26)));

            host.focusable(card, "home-curated-history:" + i);
            TvV17PosterCard.focus(a, card, name, false);
            card.setContentDescription(
                    (entry.title == null ? "" : entry.title)
                            + " · "
                            + formatCuratedHistoryBadge(entry));
            card.setOnClickListener(v -> a.resumeHistory(entry));
            final Runnable[] pendingPrefetch = new Runnable[1];
            card.setOnFocusChangeListener(
                    (v, f) -> {
                        TvV17PosterCard.focus(a, card, name, f);
                        if (pendingPrefetch[0] != null) {
                            v.removeCallbacks(pendingPrefetch[0]);
                            pendingPrefetch[0] = null;
                        }
                        if (f) {
                            maybeFollowCardAmbient(art);
                        } else if (host.heroPreviewAnchorView == v) {
                            cancelHeroPreview();
                        }
                        if (f && entry.title != null && !entry.title.trim().isEmpty()) {
                            Cms.Video histStub = buildCuratedHistoryHeroStub(entry);
                            String histBadge = formatCuratedHistoryBadge(entry);
                            String histEyebrow =
                                    histBadge.isEmpty()
                                            ? HomeScreen.CURATED_HISTORY_SHELF_TITLE
                                            : (HomeScreen.CURATED_HISTORY_SHELF_TITLE
                                                    + " · "
                                                    + histBadge.replace("▶ ", ""));
                            scheduleHeroPreview(v, histStub, histEyebrow, false);
                        }
                        if (f && fullRowHsv != null && host.crossShelfTarget != v) {
                            int stepPx =
                                    strip.getChildCount() >= 2
                                                    && strip.getChildAt(1).getLeft()
                                                            > strip.getChildAt(0).getLeft()
                                            ? (strip.getChildAt(1).getLeft()
                                                    - strip.getChildAt(0).getLeft())
                                            : (v.getWidth() + a.dp(12));
                            int maxScroll = Math.max(0, strip.getWidth() - fullRowHsv.getWidth());
                            int refScroll =
                                    maxScroll == 0 ? 0 : Math.min(plannedScrollX[0], maxScroll);
                            int targetX =
                                    computeShelfScrollX(
                                            refScroll, v.getLeft(), stepPx, leftPad, maxScroll);
                            if (targetX != plannedScrollX[0] || shelfScrollStep[0] != null) {
                                plannedScrollX[0] = targetX;
                                if (a.reduced) {
                                    if (shelfScrollStep[0] != null) {
                                        MotionLoop.remove(shelfScrollStep[0]);
                                        shelfScrollStep[0] = null;
                                    }
                                    shelfScrollSpring.snap(targetX);
                                    fullRowHsv.scrollTo(targetX, 0);
                                } else {
                                    if (shelfScrollStep[0] == null) {
                                        shelfScrollSpring.snap(fullRowHsv.getScrollX());
                                    }
                                    shelfScrollSpring.target(targetX);
                                    if (shelfScrollStep[0] == null && shelfScrollSpring.step(0f)) {
                                        shelfScrollStep[0] =
                                                dt -> {
                                                    if (!fullRowHsv.isAttachedToWindow()) {
                                                        shelfScrollStep[0] = null;
                                                        return false;
                                                    }
                                                    boolean moving = shelfScrollSpring.step(dt);
                                                    fullRowHsv.scrollTo(
                                                            Math.max(
                                                                    0,
                                                                    Math.min(
                                                                            Math.max(
                                                                                    0,
                                                                                    strip.getWidth()
                                                                                            - fullRowHsv
                                                                                                    .getWidth()),
                                                                            Math.round(
                                                                                    shelfScrollSpring
                                                                                            .value))),
                                                            0);
                                                    if (!moving) shelfScrollStep[0] = null;
                                                    return moving;
                                                };
                                        MotionLoop.add(shelfScrollStep[0]);
                                    }
                                }
                            }
                        }
                        if (f && !a.reduced) {
                            Runnable task =
                                    () -> {
                                        pendingPrefetch[0] = null;
                                        if (v.hasFocus() && host.active() && !host.navigationBusy) {
                                            CatalogScreen.prefetchHistoryEntry(a, entry);
                                        }
                                    };
                            pendingPrefetch[0] = task;
                            v.postDelayed(task, 200L);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i + 1 < count) lp.rightMargin = a.dp(12);
            strip.addView(card, lp);
            host.curatedHistoryCards.add(card);
        }
    }

    static int computeCuratedHeroHeightDp(int winHDp, boolean fullBleedTvHero, boolean tvTopBar) {
        if (!fullBleedTvHero) return 256;
        int minFloor = tvTopBar ? 334 : 316;
        return Math.max(minFloor, Math.min(460, Math.round(winHDp * 0.72f)));
    }

    /**
     * Computes the independent full-bleed immersive backdrop stage height (clamped strictly to
     * 88%..92% of viewport height, targeting 92% e.g. 497dp on a 540dp 1080p TV viewport) so the
     * lowered top shelf floats seamlessly over the melting lower half of the 16:9 still.
     */
    static int computeImmersiveBackdropStageHeightDp(int winHDp) {
        if (winHDp <= 0) return 0;
        int minH = (int) Math.ceil(winHDp * 0.88f);
        int maxH = (int) Math.floor(winHDp * 0.92f);
        int targetH = Math.round(winHDp * 0.915f);
        return Math.max(minH, Math.min(maxH, targetH));
    }

    static float computeBottomFeatherAlpha(float yNorm) {
        return KinoHeroBackdropStageView.computeBottomFeatherAlpha(yNorm);
    }

    /**
     * Enforces single-source-of-color-truth: card poster host.ambient sampling is ONLY allowed when the
     * full-bleed hero stage is disabled or has scrolled completely offscreen (>= 72% stage height).
     */
    static boolean shouldAllowCardAmbientFollow(
            boolean fullBleedTvHero, int scrollY, int stageHeightPx) {
        if (!fullBleedTvHero || stageHeightPx <= 0) return true;
        return scrollY >= Math.round(stageHeightPx * 0.72f);
    }

    /** Smoothly eases backdrop stage alpha from 1.0 to 0.0 across scrollY in [0, 0.72 * stageH]. */
    static float computeBackdropScrollAlpha(int scrollY, int stageHeightPx) {
        if (stageHeightPx <= 0) return 0f;
        if (scrollY <= 0) return 1f;
        float fadeSpan = stageHeightPx * 0.72f;
        if (scrollY >= fadeSpan) return 0f;
        float t = scrollY / fadeSpan;
        float smooth = t * t * (3f - 2f * t);
        return Math.max(0f, Math.min(1f, 1f - smooth));
    }

    /** Computes damped 0.35x upward parallax offset for the decoupled backdrop stage. */
    static float computeBackdropParallaxY(int scrollY, int stageHeightPx) {
        if (stageHeightPx <= 0 || scrollY <= 0) return 0f;
        return -Math.max(0, scrollY) * 0.35f;
    }

    static int estimateCuratedHeroMaxInfoHeightDp(int winHDp, boolean fullBleedTvHero) {
        boolean compactHero = fullBleedTvHero && winHDp <= 470;
        int logoMaxH = fullBleedTvHero ? (compactHero ? 54 : 96) : 54;
        int textMaxH = fullBleedTvHero ? (compactHero ? 64 : 96) : 64;
        int titleMaxH =
                TvArtisticTitleView.estimateMaxTitleHeightDp(logoMaxH, textMaxH, compactHero);
        // eyebrow(17) + gap(4) + titleMaxH + gap(5) + metaRow(23) + gap(6) + desc(40) + gap(12) +
        // playBtn(44)
        return 17 + 4 + titleMaxH + 5 + 23 + 6 + 40 + 12 + 44;
    }

    static boolean heroVisibleForArtwork(int scrollY, int height, boolean topLibraryRow) {
        return computeBackdropScrollAlpha(scrollY, height) > 0.005f
                && (!topLibraryRow || scrollY < height * 0.55f);
    }

    private boolean heroVisibleForArtwork(boolean topLibraryRow) {
        int scrollY = a.scroll == null ? 0 : a.scroll.getScrollY();
        return !host.fullBleedTvHero
                || heroVisibleForArtwork(scrollY, host.heroBackdropStageHeightPx, topLibraryRow);
    }

    void syncBackdropScrollState(int scrollY) {
        if (host.heroBackdropStage == null) return;
        float alpha = computeBackdropScrollAlpha(scrollY, host.heroBackdropStageHeightPx);
        float parallaxY = computeBackdropParallaxY(scrollY, host.heroBackdropStageHeightPx);
        // Group alpha on the large layered hero allocates a full offscreen target on older HWUI.
        // During travel draw its normal opaque composition or cull it; restore exact art on idle.
        if (host.navigationBusy
                && (android.os.Build.VERSION.SDK_INT <= 28 || TvGlassTier.isWeakTvGpu())) {
            alpha = alpha >= 0.5f ? 1f : 0f;
            parallaxY = 0f;
        }
        if (alpha > 0.005f && host.heroBackdropStage.getTranslationY() != parallaxY)
            host.heroBackdropStage.setTranslationY(parallaxY);
        if (host.heroBackdropStage.getAlpha() != alpha) host.heroBackdropStage.setAlpha(alpha);
        int desiredVis = alpha <= 0.005f ? View.INVISIBLE : View.VISIBLE;
        if (host.heroBackdropStage.getVisibility() != desiredVis) {
            host.heroBackdropStage.setVisibility(desiredVis);
        }
        if (host.deferredHeroDisplay != null
                && !host.navigationBusy
                && desiredVis == View.VISIBLE
                && host.active()
                && a.current != null
                && a.current.home) {
            Runnable display = host.deferredHeroDisplay;
            host.deferredHeroDisplay = null;
            display.run();
        }
    }

    void maybeFollowCardAmbient(ImageView art) {
        if (host.ambient == null || art == null) return;
        int sy = a.scroll != null ? a.scroll.getScrollY() : 0;
        if (shouldAllowCardAmbientFollow(host.fullBleedTvHero, sy, host.heroBackdropStageHeightPx)) {
            host.ambient.follow(art);
        }
    }

    private Cms.Video buildCuratedHistoryHeroStub(WatchHistory.Entry entry) {
        Cms.Video stub = new Cms.Video();
        stub.id = entry.id == null ? "" : entry.id;
        stub.title = entry.title == null ? "" : entry.title;
        stub.poster = entry.poster == null ? "" : entry.poster;
        String badge = formatCuratedHistoryBadge(entry);
        stub.remarks = badge;
        StringBuilder desc = new StringBuilder();
        if (!badge.isEmpty()) {
            desc.append("上次观看至 ").append(badge.replace("▶ ", ""));
        }
        if (entry.duration > 0 && entry.position > 0 && !entry.complete()) {
            if (desc.length() > 0) desc.append(" · ");
            desc.append(PlaybackController.formatTime(entry.position))
                    .append(" / ")
                    .append(PlaybackController.formatTime(entry.duration));
        }
        if (entry.line != null && !entry.line.trim().isEmpty()) {
            if (desc.length() > 0) desc.append(" · ");
            desc.append(entry.line.trim());
        }
        stub.description = desc.length() > 0 ? desc.toString() : "点击卡片即可直接从上次观看进度继续播放";
        return stub;
    }

    private void detachBackdropStageFromRoot() {
        if (host.heroBackdropStage != null) {
            android.view.ViewParent p = host.heroBackdropStage.getParent();
            if (p instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) p).removeView(host.heroBackdropStage);
            }
            host.heroBackdropStage = null;
        }
        if (a.root != null) {
            View stale = a.root.findViewWithTag("home-immersive-backdrop-stage");
            while (stale != null) {
                a.root.removeView(stale);
                stale = a.root.findViewWithTag("home-immersive-backdrop-stage");
            }
        }
        host.heroBackdropStageHeightPx = 0;
        host.heroAmbientPlaceholder = null;
        host.heroArt = null;
        host.heroFeatherScrim = null;
    }

    private void mountOrReuseFullBleedBackdropStage(int stageHeightPx) {
        host.heroBackdropStageHeightPx = Math.max(0, stageHeightPx);
        if (a.root == null) return;
        if (host.heroBackdropStage != null && host.heroBackdropStage.getParent() == a.root) {
            android.view.ViewGroup.LayoutParams lp = host.heroBackdropStage.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
                if (flp.width != FrameLayout.LayoutParams.MATCH_PARENT
                        || flp.height != stageHeightPx
                        || flp.gravity != Gravity.TOP) {
                    flp.width = FrameLayout.LayoutParams.MATCH_PARENT;
                    flp.height = stageHeightPx;
                    flp.gravity = Gravity.TOP;
                    host.heroBackdropStage.setLayoutParams(flp);
                }
            }
            int scrollIdx = a.scroll != null ? a.root.indexOfChild(a.scroll) : -1;
            int stageIdx = a.root.indexOfChild(host.heroBackdropStage);
            if (scrollIdx >= 0 && stageIdx > scrollIdx) {
                a.root.removeView(host.heroBackdropStage);
                a.root.addView(
                        host.heroBackdropStage,
                        Math.max(0, a.root.indexOfChild(a.scroll)),
                        new FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT, stageHeightPx, Gravity.TOP));
            }
            if (host.heroArt != null && host.heroArt.currentBitmap() != null) {
                fadeOutHeroPlaceholder();
            }
            return;
        }
        detachBackdropStageFromRoot();
        host.heroBackdropStageHeightPx = Math.max(0, stageHeightPx);
        KinoHeroBackdropStageView stage = new KinoHeroBackdropStageView(a, true);
        stage.setTag("home-immersive-backdrop-stage");

        KinoHeroAmbientPlaceholderView placeholder = new KinoHeroAmbientPlaceholderView(a);
        stage.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

        KinoHeroCoverImageView cover = new KinoHeroCoverImageView(a, a.reduced, HomeScreen.HERO_CROSSFADE_DURATION_MS, MotionTokens.createDecelerateInterpolator());
        cover.setTag("home-hero-cover");
        cover.setBitmapListener(bm -> fadeOutHeroPlaceholder());
        stage.addView(cover, new FrameLayout.LayoutParams(-1, -1));

        KinoHeroFeatherScrimView scrim = new KinoHeroFeatherScrimView(a);
        stage.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout.LayoutParams stageLp =
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, stageHeightPx, Gravity.TOP);
        int scrollIdx = a.scroll != null ? a.root.indexOfChild(a.scroll) : -1;
        if (scrollIdx >= 0) {
            a.root.addView(stage, Math.max(0, scrollIdx), stageLp);
        } else {
            a.root.addView(stage, stageLp);
        }
        host.heroBackdropStage = stage;
        host.heroAmbientPlaceholder = placeholder;
        host.heroArt = cover;
        host.heroFeatherScrim = scrim;
    }

    private void fadeOutHeroPlaceholder() {
        final KinoHeroAmbientPlaceholderView placeholder = host.heroAmbientPlaceholder;
        if (placeholder == null || placeholder.getVisibility() != View.VISIBLE) return;
        if (a.reduced || !placeholder.isShown()) {
            placeholder.animate().cancel();
            placeholder.setAlpha(0f);
            placeholder.setVisibility(View.GONE);
            return;
        }
        placeholder.animate().cancel();
        placeholder
                .animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction(
                        () -> {
                            if (placeholder == host.heroAmbientPlaceholder) {
                                placeholder.setVisibility(View.GONE);
                            }
                        })
                .start();
    }

    void cancelHeroPreview() {
        host.heroPreviewToken[0]++;
        if (host.pendingHeroPreview != null) {
            a.ui.removeCallbacks(host.pendingHeroPreview);
            host.pendingHeroPreview = null;
        }
        host.heroPreviewAnchorView = null;
        host.deferredHeroDisplay = null;
    }

    void scheduleHeroPreview(final Cms.Video item, final String eyebrowLabel) {
        scheduleHeroPreview(a != null ? a.getCurrentFocus() : null, item, eyebrowLabel, false);
    }

    void scheduleHeroPreview(
            final View anchorView,
            final Cms.Video item,
            final String eyebrowLabel,
            final boolean requireTopLibraryScrollZone) {
        if (!host.fullBleedTvHero || host.heroBackdropStageHeightPx <= 0 || item == null) return;
        if (item.title == null || item.title.trim().isEmpty()) return;
        cancelHeroPreview();
        host.heroPreviewAnchorView = anchorView;
        final int previewTicket = host.ticket;
        final int token = host.heroPreviewToken[0];
        Runnable task =
                new Runnable() {
                    @Override
                    public void run() {
                        host.pendingHeroPreview = null;
                        if (!host.active()
                                || previewTicket != host.ticket
                                || token != host.heroPreviewToken[0]
                                || a.current == null
                                || !a.current.home
                                || host.hasModalDialogOpen()) {
                            return;
                        }
                        if (anchorView != null && !anchorView.hasFocus()) {
                            return;
                        }
                        if (host.navigationBusy || !heroVisibleForArtwork(requireTopLibraryScrollZone)) {
                            // Only the latest focused card is kept. Scroll settlement or return to
                            // the visible hero rechecks its generation, owner and library cutoff.
                            host.deferredHeroDisplay = this;
                            return;
                        }
                        bindHeroDisplay(item, eyebrowLabel, true, true, 1, null, -1);
                    }
                };
        if (heroVisibleForArtwork(requireTopLibraryScrollZone)) {
            host.pendingHeroPreview = task;
            a.ui.postDelayed(task, HomeScreen.HERO_FOCUS_DEBOUNCE_MS);
        } else {
            host.deferredHeroDisplay = task;
        }
    }

    private void restoreCuratedHeroItem(boolean animateText) {
        if (host.activeHeroList == null || host.activeHeroList.isEmpty()) return;
        int idx = Math.max(0, Math.min(host.activeHeroList.size() - 1, host.curatedHeroIndex));
        host.curatedHeroIndex = idx;
        Cms.Video heroItem = host.activeHeroList.get(idx);
        bindHeroDisplay(
                heroItem,
                TvCuratedHome.heroEyebrowFor(heroItem),
                false,
                animateText,
                -1,
                host.activeHeroList,
                idx);
    }

    private int[] sampleHeroBottomEdgeCached(android.graphics.Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return null;
        int[] cached = host.heroBottomEdgeColors.get(bmp);
        if (cached != null) return cached;
        try {
            int c0 = HomeAmbient.sampleHeroBottomEdge(bmp, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sampleHeroBottomEdge(bmp, 1));
            int[] pair = new int[] {c0, c1};
            host.heroBottomEdgeColors.put(bmp, pair);
            return pair;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String buildHeroDisplayKey(Cms.Video item, String eyebrowText) {
        if (item == null) return "";
        return (eyebrowText == null ? "" : eyebrowText)
                + "|"
                + (item.id == null ? "" : item.id)
                + "|"
                + (item.title == null ? "" : item.title)
                + "|"
                + (item.year == null ? "" : item.year);
    }

    private void bindHeroDisplay(
            final Cms.Video item,
            final String eyebrowText,
            final boolean isPreview,
            final boolean animateText,
            final int slideDir,
            final List<Cms.Video> carouselForPrewarm,
            final int carouselIdx) {
        if (item == null || host.heroArt == null || host.heroArtisticTitle == null) return;
        boolean carouselFocused = !isPreview && host.curatedHeroBtn != null && host.curatedHeroBtn.hasFocus();
        if (host.fullBleedTvHero
                && ((host.navigationBusy && !carouselFocused) || !heroVisibleForArtwork(false))) {
            host.deferredHeroDisplay =
                    () ->
                            bindHeroDisplay(
                                    item,
                                    eyebrowText,
                                    isPreview,
                                    animateText,
                                    slideDir,
                                    carouselForPrewarm,
                                    carouselIdx);
            return;
        }
        host.deferredHeroDisplay = null;
        final String label =
                (eyebrowText != null && !eyebrowText.trim().isEmpty())
                        ? eyebrowText.trim()
                        : TvCuratedHome.heroEyebrowFor(item);
        String nextKey = buildHeroDisplayKey(item, label);
        if (nextKey.equals(host.activeHeroDisplayKey) && host.heroPreviewActive == isPreview) {
            if (host.ambient != null && host.lastHeroAmbientC0 != 0 && !host.hasModalDialogOpen()) {
                int sy = a.scroll != null ? a.scroll.getScrollY() : 0;
                if (!shouldAllowCardAmbientFollow(host.fullBleedTvHero, sy, host.heroBackdropStageHeightPx)) {
                    host.ambient.followHeroColors(host.lastHeroAmbientC0, host.lastHeroAmbientC1);
                }
            }
            return;
        }
        host.activeHeroDisplayKey = nextKey;
        host.heroPreviewActive = isPreview;

        String heroSub = TvArtisticTitleView.extractEnglishSubtitle(item);
        ImmersivePoster.ArtworkBundle cachedArt = ImmersivePoster.peekMemoryArtwork(item);
        if (host.heroAmbientPlaceholder != null) {
            int heroBase = MobileDetailScreen.defaultAmbientForTitle(item.title);
            host.heroAmbientPlaceholder.setColors(heroBase, HomeAmbient.harmonizeSecondary(heroBase, 0xff283548));
            if (cachedArt != null && cachedArt.leftColor != 0) {
                host.heroAmbientPlaceholder.setColors(cachedArt.leftColor, cachedArt.rightColor);
            }
        }
        if (host.heroEyebrowView != null) {
            host.heroEyebrowView.setText(label);
        }
        host.heroArtisticTitle.setTitleContent(
                item.title, heroSub, item.year, cachedArt != null ? cachedArt.logoUrl : "");
        if (host.heroMetaTv != null) {
            String meta = formatCuratedHeroMeta(item);
            if (meta.isEmpty() && item.remarks != null && !item.remarks.trim().isEmpty()) {
                meta = item.remarks.trim();
            }
            host.heroMetaTv.setText(meta);
        }
        if (host.heroScorePill != null) {
            if (item.doubanScore != null && !item.doubanScore.isEmpty()) {
                host.heroScorePill.setText("评分 " + item.doubanScore);
                host.heroScorePill.setVisibility(View.VISIBLE);
            } else {
                host.heroScorePill.setVisibility(View.GONE);
            }
        }
        if (host.heroDescTv != null) {
            host.heroDescTv.setText(formatCuratedHeroSummary(item));
        }
        if (!isPreview) {
            if (host.heroSyncLeftEdge != null) host.heroSyncLeftEdge.run();
            if (host.heroDotsRow != null && host.activeHeroList != null) {
                int activeDotIdx =
                        carouselIdx >= 0
                                ? carouselIdx
                                : Math.max(
                                        0, Math.min(host.activeHeroList.size() - 1, host.curatedHeroIndex));
                updateHeroDots(activeDotIdx, host.activeHeroList.size());
                host.heroDotsRow.setAlpha(1f);
            }
            if (host.heroSwipeHint != null) host.heroSwipeHint.setAlpha(1f);
        } else {
            if (host.heroDotsRow != null) host.heroDotsRow.setAlpha(0.42f);
            if (host.heroSwipeHint != null) host.heroSwipeHint.setAlpha(0.45f);
        }

        if (animateText && !a.reduced) {
            float offsetPx = slideDir * a.dp(isPreview ? 6 : 10);
            View[] textViews =
                    new View[] {host.heroEyebrowView, host.heroArtisticTitle, host.heroMetaRow, host.heroDescTv};
            for (View tv : textViews) {
                if (tv == null) continue;
                tv.animate().cancel();
                tv.setAlpha(isPreview ? 0.35f : 1f);
                tv.setTranslationX(offsetPx);
                tv.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(isPreview ? 190L : 120L)
                        .setInterpolator(MotionTokens.createDecelerateInterpolator())
                        .start();
            }
        }

        final int heroTargetW = a.windowWidth();
        final int heroTargetH =
                host.fullBleedTvHero && host.heroBackdropStageHeightPx > 0
                        ? host.heroBackdropStageHeightPx
                        : (host.curatedHeroHeightPx > 0 ? host.curatedHeroHeightPx : a.dp(256));
        final int heroTicket = host.ticket;
        final int reqToken = ++host.heroImageToken[0];
        if (host.pendingHeroLoad != null) {
            a.ui.removeCallbacks(host.pendingHeroLoad);
            host.pendingHeroLoad = null;
        }
        if (host.pendingHeroPrewarm != null) {
            a.ui.removeCallbacks(host.pendingHeroPrewarm);
            host.pendingHeroPrewarm = null;
        }
        final KinoHeroCoverImageView targetArt = host.heroArt;
        final KinoHeroAmbientPlaceholderView targetPlaceholder = host.heroAmbientPlaceholder;
        final TvArtisticTitleView targetTitle = host.heroArtisticTitle;
        final Runnable loadHeroNow =
                () -> {
                    if (!host.active()
                            || heroTicket != host.ticket
                            || reqToken != host.heroImageToken[0]
                            || a.current == null
                            || !a.current.home
                            || host.hasModalDialogOpen()) {
                        return;
                    }
                    ImmersivePoster.loadOfficialLandscapeInto(
                            a,
                            item,
                            targetArt,
                            host.heroImageToken,
                            reqToken,
                            heroTargetW,
                            heroTargetH,
                            new ImmersivePoster.HeroArtworkCallback() {
                                @Override
                                public void onHeroColors(int c0, int c1) {
                                    if (!host.active()
                                            || heroTicket != host.ticket
                                            || reqToken != host.heroImageToken[0]) {
                                        return;
                                    }
                                    int effC0 = c0;
                                    int effC1 = c1;
                                    android.graphics.Bitmap curBmp =
                                            targetArt != null ? targetArt.currentBitmap() : null;
                                    if (curBmp != null && !curBmp.isRecycled()) {
                                        int[] sampled = sampleHeroBottomEdgeCached(curBmp);
                                        if (sampled != null) {
                                            effC0 = sampled[0];
                                            effC1 = sampled[1];
                                        }
                                    }
                                    host.lastHeroAmbientC0 = effC0;
                                    host.lastHeroAmbientC1 = effC1;
                                    if (targetPlaceholder != null) {
                                        targetPlaceholder.setColors(effC0, effC1);
                                    }
                                    if (host.ambient != null && !host.hasModalDialogOpen()) {
                                        int sy = a.scroll != null ? a.scroll.getScrollY() : 0;
                                        boolean allowHeroColor =
                                                host.fullBleedTvHero
                                                        ? !shouldAllowCardAmbientFollow(
                                                                true, sy, host.heroBackdropStageHeightPx)
                                                        : sy < heroTargetH / 3;
                                        if (allowHeroColor) {
                                            host.ambient.followHeroColors(effC0, effC1);
                                        }
                                    }
                                }

                                @Override
                                public void onHeroLogo(String logoUrl) {
                                    if (host.active()
                                            && heroTicket == host.ticket
                                            && reqToken == host.heroImageToken[0]
                                            && targetTitle != null
                                            && logoUrl != null
                                            && !logoUrl.isEmpty()) {
                                        targetTitle.updateLogoUrl(logoUrl);
                                    }
                                }
                            });
                };
        // Paint the new title and indicator first. A newer input can supersede this lookup.
        host.pendingHeroLoad = loadHeroNow;
        a.ui.post(loadHeroNow);
        if (carouselForPrewarm != null && carouselForPrewarm.size() > 1 && carouselIdx >= 0) {
            final int size = carouselForPrewarm.size();
            int direction = slideDir < 0 ? -1 : 1;
            final Cms.Video nextHero =
                    carouselForPrewarm.get((carouselIdx + direction + size) % size);
            host.pendingHeroPrewarm =
                    () -> {
                        if (!host.active()
                                || heroTicket != host.ticket
                                || reqToken != host.heroImageToken[0]
                                || a.current == null
                                || !a.current.home
                                || host.hasModalDialogOpen()) {
                            return;
                        }
                        if (!host.navigationBusy && heroVisibleForArtwork(false)) {
                            ImmersivePoster.prewarmArtworkAndLogo(
                                    a, nextHero, heroTargetW, heroTargetH);
                        }
                    };
            a.ui.postDelayed(host.pendingHeroPrewarm, 420L);
        }
    }

    private void updateHeroDots(int index, int count) {
        if (host.heroDotsRow.getChildCount() != count) {
            host.heroDotsRow.removeAllViews();
            for (int i = 0; i < count; i++) {
                View dot = new View(a);
                dot.setBackground(a.bg(0x58ffffff, 999));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(6), a.dp(5));
                if (i > 0) lp.leftMargin = a.dp(5);
                host.heroDotsRow.addView(dot, lp);
            }
        }
        for (int i = 0; i < count; i++) {
            View dot = host.heroDotsRow.getChildAt(i);
            boolean selected = i == index;
            if (dot.isSelected() == selected) continue;
            dot.setSelected(selected);
            dot.setBackground(a.bg(selected ? 0xffffffff : 0x58ffffff, 999));
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) dot.getLayoutParams();
            lp.width = a.dp(selected ? 20 : 6);
            dot.setLayoutParams(lp);
        }
    }

    private View buildCuratedHeroCard(final List<Cms.Video> heroList) {
        float density = Math.max(0.5f, a.getResources().getDisplayMetrics().density);
        int winHDp = Math.round(a.windowHeight() / density);
        boolean tvTopBar = a.homeDock != null && a.homeDock.tvTopLabeled;
        int heroHeightDp = computeCuratedHeroHeightDp(winHDp, host.fullBleedTvHero, tvTopBar);
        host.curatedHeroHeightPx = host.fullBleedTvHero ? a.dp(heroHeightDp) : 0;

        final FrameLayout hero = new FrameLayout(a);
        hero.setTag("home-curated-hero");
        if (!host.fullBleedTvHero) {
            detachBackdropStageFromRoot();
            hero.setClipToOutline(true);
            GradientDrawable fallbackBg = new GradientDrawable();
            fallbackBg.setColor(0xff141822);
            fallbackBg.setCornerRadius(a.dp(20));
            hero.setBackground(fallbackBg);

            KinoHeroBackdropStageView artLayer = new KinoHeroBackdropStageView(a, false);
            artLayer.setClipToOutline(true);
            hero.addView(artLayer, new FrameLayout.LayoutParams(-1, -1));

            KinoHeroAmbientPlaceholderView placeholder = new KinoHeroAmbientPlaceholderView(a);
            artLayer.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

            KinoHeroCoverImageView cover = new KinoHeroCoverImageView(a, a.reduced, HomeScreen.HERO_CROSSFADE_DURATION_MS, MotionTokens.createDecelerateInterpolator());
            cover.setTag("home-hero-cover");
            cover.setBitmapListener(bm -> fadeOutHeroPlaceholder());
            artLayer.addView(cover, new FrameLayout.LayoutParams(-1, -1));

            KinoHeroFeatherScrimView scrim = new KinoHeroFeatherScrimView(a);
            artLayer.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

            host.heroAmbientPlaceholder = placeholder;
            host.heroArt = cover;
            host.heroFeatherScrim = scrim;
        } else {
            hero.setBackground(null);
            int stageHeightDp = computeImmersiveBackdropStageHeightDp(winHDp);
            mountOrReuseFullBleedBackdropStage(a.dp(stageHeightDp));
        }
        hero.setLayoutParams(new LinearLayout.LayoutParams(-1, a.dp(heroHeightDp)));

        LinearLayout info = a.vertical();
        info.setBackground(null);
        info.setGravity(Gravity.BOTTOM | Gravity.START);
        info.setPadding(
                host.fullBleedTvHero ? host.tvContentLeftPadPx : a.dp(30),
                a.dp(host.fullBleedTvHero ? (tvTopBar ? 70 : 24) : 20),
                host.fullBleedTvHero ? host.tvContentRightPadPx : a.dp(30),
                a.dp(host.fullBleedTvHero ? 26 : 20));
        info.setClipChildren(false);
        info.setClipToPadding(false);

        Cms.Video initialHero =
                heroList.isEmpty()
                        ? null
                        : heroList.get(
                                Math.max(0, Math.min(heroList.size() - 1, host.curatedHeroIndex)));
        final TextView eyebrow = a.text(TvCuratedHome.heroEyebrowFor(initialHero), 12f, 0xdceef4ff);
        eyebrow.setTypeface(null, Typeface.BOLD);
        UiCompat.setShadowLayer(eyebrow, a.dp(6), 0, a.dp(1), 0xb0000000);
        info.addView(eyebrow);
        a.gap(info, 5);

        boolean compactHero = host.fullBleedTvHero && winHDp <= 470;
        int logoMaxW = host.fullBleedTvHero ? (compactHero ? 400 : 480) : 360;
        int logoMaxH = host.fullBleedTvHero ? (compactHero ? 54 : 96) : 54;
        int textMaxH = host.fullBleedTvHero ? (compactHero ? 64 : 96) : 64;
        final TvArtisticTitleView artisticTitle = new TvArtisticTitleView(a);
        artisticTitle.setTag("home-hero-title");
        artisticTitle.setAnimateLogoArrival(false);
        artisticTitle.setCompactMode(compactHero);
        artisticTitle.setBaseTextSizeSp(host.fullBleedTvHero ? (compactHero ? 30f : 38f) : 26f);
        artisticTitle.setMaxTextWidthPx(a.dp(580));
        artisticTitle.setMaxLogoBoundsDp(logoMaxW, logoMaxH);
        artisticTitle.setMaxTextHeightDp(textMaxH);
        info.addView(artisticTitle, new LinearLayout.LayoutParams(a.dp(580), -2));
        a.gap(info, 6);

        final LinearLayout metaRow = a.row();
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView metaTv = a.text("", 14f, 0xe8ebebf5);
        metaTv.setSingleLine(true);
        metaTv.setEllipsize(TextUtils.TruncateAt.END);
        UiCompat.setShadowLayer(metaTv, a.dp(6), 0, a.dp(1), 0xaa000000);
        metaRow.addView(metaTv);

        final TextView scorePill = a.text("", 12f, 0xff101218);
        scorePill.setTypeface(null, Typeface.BOLD);
        scorePill.setSingleLine(true);
        scorePill.setPadding(a.dp(9), a.dp(2.5f), a.dp(9), a.dp(2.5f));
        scorePill.setBackground(a.bg(0xf2f5f5f7, 8));
        LinearLayout.LayoutParams scoreLp = new LinearLayout.LayoutParams(-2, -2);
        scoreLp.leftMargin = a.dp(10);
        metaRow.addView(scorePill, scoreLp);
        info.addView(metaRow, new LinearLayout.LayoutParams(-2, -2));
        a.gap(info, 6);

        final TextView descTv = a.text("", 13.5f, 0xd8dce4f2);
        descTv.setMaxLines(2);
        descTv.setEllipsize(TextUtils.TruncateAt.END);
        descTv.setLineSpacing(a.dp(2f), 1.05f);
        UiCompat.setShadowLayer(descTv, a.dp(6), 0, a.dp(1), 0xa8000000);
        info.addView(descTv, new LinearLayout.LayoutParams(a.dp(520), -2));
        a.gap(info, 12);

        LinearLayout actionRow = a.row();
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setClipChildren(false);

        final TextView playBtn = a.text("详情", 15f, 0xfff5f5f7);
        playBtn.setTypeface(null, Typeface.BOLD);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setPadding(a.dp(34), 0, a.dp(34), 0);
        host.focusable(playBtn, "home-curated-hero-play");
        playBtn.setBackground(
                TvV17Surface.rounded(0x70242b3a, a.dp(22), 0x66ffffff, Math.max(1, a.dp(1.25f))));
        playBtn.setOnFocusChangeListener(
                (v, f) -> {
                    FocusMotion.style(
                            a,
                            playBtn,
                            f,
                            0x70242b3a,
                            0xffffffff,
                            999,
                            0xfff5f5f7,
                            0xff090c14,
                            false,
                            1.055f);
                    if (f) {
                        cancelHeroPreview();
                        restoreCuratedHeroItem(host.heroPreviewActive);
                    }
                });
        actionRow.addView(playBtn, new LinearLayout.LayoutParams(-2, a.dp(44)));

        final LinearLayout dotsRow = a.row();
        dotsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(-2, -2);
        dotsLp.leftMargin = a.dp(18);
        actionRow.addView(dotsRow, dotsLp);

        final TextView swipeHint = a.text("◀ ▶ 切换热门", 11.5f, 0xaaebebf5);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(-2, -2);
        shLp.leftMargin = a.dp(14);
        actionRow.addView(swipeHint, shLp);

        info.addView(actionRow, new LinearLayout.LayoutParams(-2, -2));
        hero.addView(info, new FrameLayout.LayoutParams(-1, -1));

        final Runnable syncHeroLeftEdge =
                () -> {
                    boolean tvLeftDock = a.homeDock != null && a.homeDock.tvLeft;
                    if (tvLeftDock && host.curatedHeroIndex <= 0) {
                        a.homeDock.leftEdge(playBtn, false);
                    } else {
                        playBtn.setNextFocusLeftId(View.NO_ID);
                    }
                    swipeHint.setText(
                            tvLeftDock && host.curatedHeroIndex <= 0 ? "◀ 导航  ·  ▶ 切换热门" : "◀ ▶ 切换热门");
                };

        host.heroEyebrowView = eyebrow;
        host.heroArtisticTitle = artisticTitle;
        host.heroMetaRow = metaRow;
        host.heroMetaTv = metaTv;
        host.heroScorePill = scorePill;
        host.heroDescTv = descTv;
        host.heroDotsRow = dotsRow;
        host.heroSwipeHint = swipeHint;
        host.heroSyncLeftEdge = syncHeroLeftEdge;
        host.activeHeroList = heroList;
        host.activeHeroDisplayKey = "";
        host.heroPreviewActive = false;

        final int[] lastBoundHeroIdx = new int[] {-1};
        final int[] lastSlideDir = new int[] {1};
        final long[] lastHeroKeyTime = new long[1];
        final Runnable bindHero =
                () -> {
                    if (heroList.isEmpty()) return;
                    int idx = Math.max(0, Math.min(heroList.size() - 1, host.curatedHeroIndex));
                    boolean switchingHero =
                            (lastBoundHeroIdx[0] >= 0 && lastBoundHeroIdx[0] != idx)
                                    || host.heroPreviewActive;
                    lastBoundHeroIdx[0] = idx;
                    host.curatedHeroIndex = idx;
                    Cms.Video heroItem = heroList.get(idx);
                    bindHeroDisplay(
                            heroItem,
                            TvCuratedHome.heroEyebrowFor(heroItem),
                            false,
                            switchingHero,
                            lastSlideDir[0],
                            heroList,
                            idx);
                };

        playBtn.setOnClickListener(
                v -> {
                    if (heroList.isEmpty()) return;
                    int idx = Math.max(0, Math.min(heroList.size() - 1, host.curatedHeroIndex));
                    host.openCuratedCard(heroList.get(idx));
                });
        playBtn.setOnKeyListener(
                (v, keyCode, ev) -> {
                    if (ev.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
                            && a.homeDock != null
                            && a.homeDock.tvTopLabeled
                            && a.useTopDock()) {
                        a.homeDock.revealTopBarFromUp();
                        return true;
                    }
                    if (ev.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && heroList.size() > 1
                            && (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                    || keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) {
                        boolean tvLeftDock = a.homeDock != null && a.homeDock.tvLeft;
                        long now = ev.getEventTime();
                        if (!acceptHeroRepeat(ev.getRepeatCount(), now - lastHeroKeyTime[0]))
                            return true;
                        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                            int next =
                                    resolveCuratedHeroLeftIndex(
                                            tvLeftDock, host.curatedHeroIndex, heroList.size());
                            if (next < 0) return false;
                            host.curatedHeroIndex = next;
                            lastSlideDir[0] = -1;
                        } else {
                            host.curatedHeroIndex = (host.curatedHeroIndex + 1) % heroList.size();
                            lastSlideDir[0] = 1;
                        }
                        cancelHeroPreview();
                        lastHeroKeyTime[0] = now;
                        bindHero.run();
                        return true;
                    }
                    return false;
                });

        final float[] dragStart = new float[2];
        host.heroArt.setOnTouchListener(
                (view, event) -> {
                    switch (event.getActionMasked()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            dragStart[0] = event.getX();
                            dragStart[1] = event.getY();
                            return true;
                        case android.view.MotionEvent.ACTION_UP:
                            float dx = event.getX() - dragStart[0];
                            float dy = event.getY() - dragStart[1];
                            if (Math.abs(dx) >= a.dp(44)
                                    && Math.abs(dx) > Math.abs(dy)
                                    && heroList.size() > 1) {
                                lastSlideDir[0] = dx < 0 ? 1 : -1;
                                host.curatedHeroIndex =
                                        (host.curatedHeroIndex + lastSlideDir[0] + heroList.size())
                                                % heroList.size();
                                bindHero.run();
                            }
                            return true;
                        default:
                            return true;
                    }
                });
        host.curatedHeroBtn = playBtn;
        bindHero.run();
        return hero;
    }

    /**
     * Resolves DPAD_LEFT on the curated hero play button: moves to the previous hero card whenever
     * {@code currentIndex > 0}, enters the left dock ({@code -1}) only at card 0 when the left
     * navigation dock is active, and wraps to the last card in top-dock mode.
     */
    static int resolveCuratedHeroLeftIndex(boolean tvLeftDock, int currentIndex, int heroCount) {
        if (heroCount <= 1) return tvLeftDock ? -1 : 0;
        if (currentIndex > 0) return currentIndex - 1;
        return tvLeftDock ? -1 : (heroCount - 1);
    }

    /** Formats Hero metadata line (Year · Region · Genre) without duplicate region/genre tokens. */
    static String formatCuratedHeroMeta(Cms.Video item) {
        if (item == null) return "";
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        StringBuilder meta = new StringBuilder();
        String year = item.year == null ? "" : item.year.trim();
        if (!year.isEmpty() && seen.add(ImmersivePoster.normalizeFactTokenKey(year))) {
            meta.append(year);
        }
        String area = dedupMetaField(item.area, " / ", 2, seen);
        if (!area.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(area);
        }
        String genre = dedupMetaField(item.genre, " ", 3, seen);
        if (!genre.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(genre);
        }
        return meta.toString();
    }

    private static String dedupMetaField(
            String raw, String sep, int maxItems, java.util.Set<String> seen) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] tokens = RX_TAG_TOKENS.split(raw.trim());
        StringBuilder out = new StringBuilder();
        int added = 0;
        for (String token : tokens) {
            String clean = token.trim();
            if (clean.isEmpty()) continue;
            if (!seen.add(ImmersivePoster.normalizeFactTokenKey(clean))) continue;
            if (out.length() > 0) out.append(sep);
            out.append(clean);
            if (++added >= maxItems) break;
        }
        return out.toString();
    }

    /** Formats Hero subtitle without repeating year/country/genre from Douban card_subtitle. */
    static String formatCuratedHeroSummary(Cms.Video item) {
        if (item == null) return "点击即可从你已添加的片源自动匹配高清线路播放";
        String d = item.description == null ? "" : item.description.trim();
        if (!d.isEmpty() && !TvCuratedHome.looksLikeMetadataSubtitle(d)) {
            return d;
        }
        String actor = item.actor == null ? "" : item.actor.trim();
        if (!actor.isEmpty()) {
            return "主演：" + actor;
        }
        return "点击即可从你已添加的片源自动匹配高清线路播放";
    }

    /**
     * Keep horizontal curated shelf focus free across visible slots 1–3 before shifting the row.
     * Scrolls only when the focused card moves right of slot 3 (resting it at slot 3) or left of
     * slot 1 (resting it at slot 1).
     */
    static int computeShelfScrollX(
            int currentScrollX, int cardLeft, int slotStepPx, int leftMarginPx, int maxScrollX) {
        int clampedMax = Math.max(0, maxScrollX);
        int baseScroll = Math.max(0, Math.min(clampedMax, currentScrollX));
        int step = Math.max(1, slotStepPx);
        int minComfort = baseScroll + leftMarginPx;
        int maxComfort = baseScroll + leftMarginPx + step * 2;
        if (cardLeft > maxComfort) {
            return Math.max(0, Math.min(clampedMax, cardLeft - (leftMarginPx + step * 2)));
        }
        if (cardLeft < minComfort) {
            return Math.max(0, Math.min(clampedMax, cardLeft - leftMarginPx));
        }
        return baseScroll;
    }

    static long curatedCatalogRefreshDelayMs(boolean live, boolean stale) {
        return 0L;
    }

    static boolean acceptHeroRepeat(int repeatCount, long elapsedMs) {
        return repeatCount == 0 || elapsedMs >= 140L;
    }

    static boolean carouselHandlesKey(int key, int count, int index, boolean leftDock) {
        if (count <= 1) return false;
        return key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                || (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                        && resolveCuratedHeroLeftIndex(leftDock, index, count) >= 0);
    }

    static boolean shouldEagerLoadCuratedCard(
            boolean tvDevice, int scrollY, boolean firstShelf, int cardIndex) {
        if (!tvDevice || scrollY > 0) return true;
        return firstShelf && cardIndex >= 0 && cardIndex < 7;
    }

    static long curatedShelfHydrateDelayMs(boolean firstShelf) {
        return 0L;
    }

    private void buildCuratedShelf(
            LinearLayout parent,
            String headingText,
            String tagPrefix,
            List<Cms.Video> items,
            List<View> outCards,
            boolean firstShelf) {
        buildCuratedShelf(parent, headingText, tagPrefix, items, outCards, firstShelf, false);
    }

    private void buildCuratedShelf(
            LinearLayout parent,
            String headingText,
            String tagPrefix,
            List<Cms.Video> items,
            List<View> outCards,
            boolean firstShelf,
            boolean embeddedRight) {
        LinearLayout header = a.row();
        header.setMinimumHeight(a.dp(26));
        header.setGravity(Gravity.CENTER_VERTICAL);
        int headerLeftPad = embeddedRight ? a.dp(8) : host.tvContentLeftPadPx;
        if (host.fullBleedTvHero) {
            header.setPadding(headerLeftPad, 0, host.tvContentRightPadPx, 0);
        } else if (embeddedRight) {
            header.setPadding(headerLeftPad, 0, 0, 0);
        }
        TextView h = a.text(headingText, 18.5f, MainActivity.WHITE);
        h.setTypeface(null, Typeface.BOLD);
        host.single(h);
        header.addView(h);
        TextView sub = a.text("  ·  点击查看详情与片源", 12f, 0x99ebebf5);
        host.single(sub);
        header.addView(sub);
        parent.addView(header, new LinearLayout.LayoutParams(-1, -2));
        a.gap(parent, 10);

        final int shelfOverscanPx = a.dp(48);
        final int[] shelfRange = new int[] {Integer.MIN_VALUE, Integer.MIN_VALUE};
        final LinearLayout[] stripRef = new LinearLayout[1];
        final HomeScreen.CuratedShelfViewport hsv =
                new HomeScreen.CuratedShelfViewport(a) {
                    @Override
                    protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
                        return 0;
                    }

                    @Override
                    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
                        super.onScrollChanged(l, t, oldl, oldt);
                        LinearLayout s = stripRef[0];
                        if (l == oldl || s == null || getWidth() <= 0) return;
                        host.beginNavigation();
                        int visLeft = l - shelfOverscanPx;
                        int visRight = l + getWidth() + shelfOverscanPx;
                        int first = -1, last = -1;
                        for (int i = 0, n = s.getChildCount(); i < n; i++) {
                            View c = s.getChildAt(i);
                            if (c.getVisibility() == View.GONE) continue;
                            if (c.getRight() < visLeft || c.getLeft() > visRight) continue;
                            if (first < 0) first = i;
                            last = i;
                        }
                        if (first != shelfRange[0] || last != shelfRange[1]) {
                            shelfRange[0] = first;
                            shelfRange[1] = last;
                            s.invalidate();
                            host.resumeVisibleMissingPosters(s);
                        }
                    }
                };
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hsv.setClipChildren(false);
        hsv.setClipToPadding(false);
        hsv.setFocusable(false);

        final int leftPad =
                embeddedRight ? a.dp(8) : (host.fullBleedTvHero ? host.tvContentLeftPadPx : a.dp(2));
        final LinearLayout strip =
                new LinearLayout(a) {
                    @Override
                    protected void onLayout(boolean changed, int l, int t, int r, int b) {
                        super.onLayout(changed, l, t, r, b);
                        shelfRange[0] = Integer.MIN_VALUE;
                        shelfRange[1] = Integer.MIN_VALUE;
                    }

                    @Override
                    protected void dispatchDraw(android.graphics.Canvas canvas) {
                        int vw = hsv.getWidth();
                        if (vw <= 0) {
                            super.dispatchDraw(canvas);
                            return;
                        }
                        int sx = hsv.getScrollX();
                        int visLeft = sx - shelfOverscanPx;
                        int visRight = sx + vw + shelfOverscanPx;
                        long drawTime = getDrawingTime();
                        int first = -1, last = -1;
                        for (int i = 0, n = getChildCount(); i < n; i++) {
                            View c = getChildAt(i);
                            if (c.getVisibility() == View.GONE) continue;
                            if (c.getRight() < visLeft || c.getLeft() > visRight) continue;
                            if (first < 0) first = i;
                            last = i;
                            drawChild(canvas, c, drawTime);
                        }
                        shelfRange[0] = first;
                        shelfRange[1] = last;
                    }
                };
        strip.setOrientation(LinearLayout.HORIZONTAL);
        stripRef[0] = strip;
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        strip.setPadding(
                leftPad, a.dp(8), host.fullBleedTvHero ? host.tvContentRightPadPx : a.dp(12), a.dp(10));
        hsv.addView(strip, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
        parent.addView(hsv, new LinearLayout.LayoutParams(-1, -2));

        final int[] plannedScrollX = new int[] {0};
        final MotionSpring shelfScrollSpring = new MotionSpring(0f, 18.5f, 0.35f);
        final MotionLoop.Step[] shelfScrollStep = new MotionLoop.Step[1];
        hsv.holdPosition =
                () -> {
                    if (shelfScrollStep[0] != null) {
                        MotionLoop.remove(shelfScrollStep[0]);
                        shelfScrollStep[0] = null;
                    }
                    plannedScrollX[0] = hsv.getScrollX();
                    shelfScrollSpring.snap(plannedScrollX[0]);
                };
        strip.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {}

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (shelfScrollStep[0] != null) {
                            MotionLoop.remove(shelfScrollStep[0]);
                            shelfScrollStep[0] = null;
                        }
                    }
                });
        int cardW = Math.max(122, Math.min(156, host.posterWidth));
        int cardWPx = a.dp(cardW);
        int cardHPx = a.dp(cardW * 1.46f);
        int count = Math.min(14, items.size());
        boolean initialHero =
                firstShelf
                        && !a.layoutReady
                        && host.curatedHeroBtn != null
                        && a.current != null
                        && (a.current.focus == null
                                || a.current.focus.equals("home-curated-hero-play"));
        int initialCount = initialDramaCards(count, initialHero, a.windowWidth(), cardWPx);
        ShelfCardBuilder cardBuilder =
                i -> {
                    final int itemIdx = i;
                    final Cms.Video item = items.get(i);
                    LinearLayout card = a.vertical();
                    TvV17PosterCard.padHomePoster(a, card, cardWPx, cardHPx);
                    card.setGravity(Gravity.CENTER_HORIZONTAL);
                    card.setClipChildren(false);
                    card.setClipToPadding(false);

                    FrameLayout artWrap = new FrameLayout(a);
                    HomeScreen.AmbientPoster art = host.new AmbientPoster();
                    art.curatedItem = item;
                    TvV17PosterCard.artwork(a, art);
                    artWrap.addView(art, new FrameLayout.LayoutParams(cardWPx, cardHPx));
                    TvV17PosterCard.attachDoubanBadge(a, artWrap, item);
                    card.addView(artWrap, new LinearLayout.LayoutParams(cardWPx, cardHPx));
                    int curScrollY = a.scroll == null ? 0 : a.scroll.getScrollY();
                    if (shouldEagerLoadCuratedCard(a.isTvDevice(), curScrollY, firstShelf, i)) {
                        art.requestCuratedArt();
                    }

                    TextView name = a.text(item.title, 13f, 0xffd0d4df);
                    host.single(name);
                    name.setPadding(a.dp(2), a.dp(7), a.dp(2), 0);
                    card.addView(name, new LinearLayout.LayoutParams(-1, a.dp(26)));

                    host.focusable(card, tagPrefix + ":" + i);
                    TvV17PosterCard.focus(a, card, name, false);
                    card.setContentDescription(item.title);
                    card.setOnClickListener(v -> host.openCuratedCard(item));
                    Runnable prewarmNearby =
                            () -> {
                                if (!host.active() || !card.hasFocus()) return;
                                for (int iNext = itemIdx + 1;
                                        iNext < Math.min(count, itemIdx + 3);
                                        iNext++) {
                                    Cms.Video next = items.get(iNext);
                                    if (next != null && next.poster != null)
                                        ImageLoader.preloadDiskCachedPoster(
                                                a,
                                                next.poster,
                                                TvV17PosterCard.focusedArtPixels(cardWPx),
                                                TvV17PosterCard.focusedArtPixels(cardHPx));
                                }
                            };
                    card.setOnFocusChangeListener(
                            (v, f) -> {
                                TvV17PosterCard.focus(a, card, name, f);
                                v.removeCallbacks(prewarmNearby);
                                if (f) {
                                    if (itemIdx >= initialCount - 2) hsv.completePendingCards();
                                    art.requestFocusedCuratedArt();
                                    maybeFollowCardAmbient(art);
                                    scheduleHeroPreview(v, item, headingText, false);
                                    if (host.navigationBusy) host.finishFocusedWork(v, prewarmNearby);
                                    else v.postDelayed(prewarmNearby, HomeScreen.HERO_FOCUS_DEBOUNCE_MS);
                                } else if (host.heroPreviewAnchorView == v) {
                                    cancelHeroPreview();
                                }
                                if (f && host.crossShelfTarget != v) {
                                    int stepPx =
                                            strip.getChildCount() >= 2
                                                            && strip.getChildAt(1).getLeft()
                                                                    > strip.getChildAt(0).getLeft()
                                                    ? (strip.getChildAt(1).getLeft()
                                                            - strip.getChildAt(0).getLeft())
                                                    : (v.getWidth() + a.dp(12));
                                    int maxScroll = Math.max(0, strip.getWidth() - hsv.getWidth());
                                    int refScroll =
                                            maxScroll == 0
                                                    ? 0
                                                    : Math.min(plannedScrollX[0], maxScroll);
                                    int targetX =
                                            computeShelfScrollX(
                                                    refScroll,
                                                    v.getLeft(),
                                                    stepPx,
                                                    leftPad,
                                                    maxScroll);
                                    if (targetX != plannedScrollX[0]
                                            || shelfScrollStep[0] != null) {
                                        plannedScrollX[0] = targetX;
                                        if (a.reduced) {
                                            if (shelfScrollStep[0] != null) {
                                                MotionLoop.remove(shelfScrollStep[0]);
                                                shelfScrollStep[0] = null;
                                            }
                                            shelfScrollSpring.snap(targetX);
                                            hsv.scrollTo(targetX, 0);
                                        } else {
                                            if (shelfScrollStep[0] == null) {
                                                shelfScrollSpring.snap(hsv.getScrollX());
                                            }
                                            shelfScrollSpring.target(targetX);
                                            if (shelfScrollStep[0] == null
                                                    && shelfScrollSpring.step(0f)) {
                                                shelfScrollStep[0] =
                                                        dt -> {
                                                            if (!hsv.isAttachedToWindow()) {
                                                                shelfScrollStep[0] = null;
                                                                return false;
                                                            }
                                                            boolean moving =
                                                                    shelfScrollSpring.step(dt);
                                                            hsv.scrollTo(
                                                                    Math.max(
                                                                            0,
                                                                            Math.min(
                                                                                    Math.max(
                                                                                            0,
                                                                                            strip
                                                                                                            .getWidth()
                                                                                                    - hsv
                                                                                                            .getWidth()),
                                                                                    Math.round(
                                                                                            shelfScrollSpring
                                                                                                    .value))),
                                                                    0);
                                                            if (!moving) shelfScrollStep[0] = null;
                                                            return moving;
                                                        };
                                                MotionLoop.add(shelfScrollStep[0]);
                                            }
                                        }
                                    }
                                }
                            });
                    if (i == 0
                            && host.ambient != null
                            && (host.ambient.wanted == null || !host.ambient.wanted.isAttachedToWindow())) {
                        maybeFollowCardAmbient(art);
                    }
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                    if (i + 1 < count) lp.rightMargin = a.dp(12);
                    strip.addView(card, lp);
                    outCards.add(card);
                };
        for (int i = 0; i < initialCount; i++) cardBuilder.append(i);
        if (initialCount < count) {
            hsv.pendingCards =
                    () -> {
                        if (!host.active()
                                || !hsv.isAttachedToWindow()
                                || a.current == null
                                || !a.current.home
                                || a.current.retainedHome != host) return;
                        for (int i = initialCount; i < count; i++) cardBuilder.append(i);
                        host.wireNavigation();
                    };
            afterFirstDraw(
                    hsv,
                    () -> {
                        if (hsv.isAttachedToWindow()
                                && host.active()
                                && a.current != null
                                && a.current.retainedHome == host) hsv.completePendingCards();
                    });
        }
        hsv.addOnLayoutChangeListener(
                (view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                    if (host.active()) host.resumeVisibleMissingPosters(strip);
                });
        if (a.isTvDevice() && (a.scroll == null || a.scroll.getScrollY() == 0)) {
            final int shelfTicket = host.ticket;
            Runnable hydrateTask =
                    () -> {
                        if (!host.active()
                                || shelfTicket != host.ticket
                                || a.current == null
                                || !a.current.home
                                || host.hasModalDialogOpen()) {
                            return;
                        }
                        host.resumeVisibleMissingPosters(strip);
                    };
            long hydrateDelay = curatedShelfHydrateDelayMs(firstShelf);
            if (hydrateDelay <= 0L) {
                strip.post(hydrateTask);
            } else {
                a.ui.postDelayed(hydrateTask, hydrateDelay);
            }
        }
    }

}
