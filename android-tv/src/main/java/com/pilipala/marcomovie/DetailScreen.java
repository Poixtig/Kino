package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immersive TV & portrait video detail screen.
 *
 * <p>Redesigned with a mobile-portrait-inspired full-bleed hero poster stage (backed by 16:9 HD
 * widescreen stills or unstretched height-fitted vertical posters over a dynamic ambient color
 * field) and a full-width multi-line episode grid where every episode displays its complete title
 * without a separate focused-title bar.
 */
final class DetailScreen {
    private static long lastLineHorizontalDpadTime;

    private DetailScreen() {}

    static void show(MainActivity a, Cms.Site s, Cms.Video listing, Cms.Video ready) {
        if (a.redirectListing(s, listing)) return;
        PlaybackControls.TV_DRAMA_SPEED_SESSION.onEnterDetailPage(
                s, ready != null ? ready : listing);
        TvDetailHost.show(a, s, listing, ready);
    }

    static boolean toggleFavorite(MainActivity a, Cms.Site site, Cms.Video video) {
        a.prefs
                .edit()
                .putString(
                        Prefs.FAVORITES,
                        Favorites.toggle(a.prefs.getString(Prefs.FAVORITES, "[]"), site.key, video))
                .apply();
        boolean selected =
                Favorites.contains(a.prefs.getString(Prefs.FAVORITES, "[]"), site.key, video.id);
        CloudSyncDialog.onFavoriteToggled(a, site.key, video.id, selected);
        return selected;
    }

    static void bindFavoriteAction(MainActivity a, Cms.Site s, Cms.Video v, Button favorite) {
        boolean isFav = Favorites.contains(a.prefs.getString(Prefs.FAVORITES, "[]"), s.key, v.id);
        favorite.setText(isFav ? "♥ 已收藏" : "♡ 加入收藏");
        styleGlassButton(a, favorite, favorite.hasFocus(), isFav);
        favorite.setOnClickListener(
                view -> {
                    boolean nowFav = toggleFavorite(a, s, v);
                    favorite.setText(nowFav ? "♥ 已收藏" : "♡ 加入收藏");
                    styleGlassButton(a, favorite, favorite.hasFocus(), nowFav);
                });
        favorite.setOnFocusChangeListener(
                (view, focus) -> {
                    boolean nowFav =
                            Favorites.contains(
                                    a.prefs.getString(Prefs.FAVORITES, "[]"), s.key, v.id);
                    styleGlassButton(a, favorite, focus, nowFav);
                });
    }

    static Button glassNavButton(
            MainActivity a, String label, String tag, final boolean activeAccent, Runnable action) {
        final Button b = a.button(label, tag, action);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setMinHeight(a.dp(36));
        b.setMinimumHeight(a.dp(36));
        b.setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(6));
        b.setClipToOutline(false);
        b.setOutlineProvider(null);
        styleGlassButton(a, b, false, activeAccent);
        b.setOnFocusChangeListener((view, focus) -> styleGlassButton(a, b, focus, activeAccent));
        b.addOnLayoutChangeListener(
                (v, l, t, r, bot, ol, ot, or, ob) -> {
                    int h = bot - t;
                    if (h > 0 && b.getBackground() instanceof GradientDrawable) {
                        ((GradientDrawable) b.getBackground()).setCornerRadius(h / 2f);
                    }
                });
        return b;
    }

    static GradientDrawable reuseOrCreatePillDrawable(View b, float cornerRadius) {
        android.graphics.drawable.Drawable existing = b.getBackground();
        if (existing instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) existing;
            gd.setCornerRadius(cornerRadius);
            return gd;
        }
        FocusMotion.unclipAncestors(b);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(cornerRadius);
        b.setBackground(gd);
        return gd;
    }

    static void applyButtonFocusScale(MainActivity a, View b, float targetScale, int durationMs) {
        boolean instant =
                a.reduced
                        || durationMs <= 0
                        || FocusMotion.isRapidKeyRepeatActive()
                        || TvGlassTier.isWeakTvGpu();
        if (instant) {
            b.animate().cancel();
            if (Math.abs(b.getScaleX() - targetScale) > 0.001f) b.setScaleX(targetScale);
            if (Math.abs(b.getScaleY() - targetScale) > 0.001f) b.setScaleY(targetScale);
        } else {
            b.animate().scaleX(targetScale).scaleY(targetScale).setDuration(durationMs).start();
        }
    }

    static void styleGlassButton(MainActivity a, Button b, boolean focused, boolean activeAccent) {
        boolean hadBg = b.getBackground() instanceof GradientDrawable;
        int pl = b.getPaddingLeft() > 0 ? b.getPaddingLeft() : a.dp(16);
        int pt = b.getPaddingTop() > 0 ? b.getPaddingTop() : a.dp(6);
        int pr = b.getPaddingRight() > 0 ? b.getPaddingRight() : a.dp(16);
        int pb = b.getPaddingBottom() > 0 ? b.getPaddingBottom() : a.dp(6);
        int h = b.getHeight() > 0 ? b.getHeight() : b.getMinimumHeight();
        GradientDrawable d = reuseOrCreatePillDrawable(b, h > 0 ? h / 2f : a.dp(19));
        if (focused) {
            d.setColor(MainActivity.WHITE);
            d.setStroke(Math.max(2, a.dp(2)), 0xffe6e8ec);
            b.setTextColor(0xff090c14);
            float scale = a.reduced ? 1f : 1.05f;
            applyButtonFocusScale(a, b, scale, 130);
            if (android.os.Build.VERSION.SDK_INT >= 21 && !TvGlassTier.isWeakTvGpu()) {
                b.setElevation(a.dp(6));
            }
        } else {
            d.setColor(activeAccent ? 0xcc3a4e68 : 0x781c202c);
            d.setStroke(Math.max(1, a.dp(1)), activeAccent ? 0x8082b4ff : 0x38ffffff);
            b.setTextColor(MainActivity.WHITE);
            applyButtonFocusScale(a, b, 1f, 130);
            if (android.os.Build.VERSION.SDK_INT >= 21 && !TvGlassTier.isWeakTvGpu()) {
                b.setElevation(0f);
            }
        }
        if (!hadBg) {
            b.setPadding(pl, pt, pr, pb);
        }
    }

    static Button heroPlayButton(MainActivity a, String label, String tag, Runnable action) {
        final Button b = a.button(label, tag, action);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinWidth(a.dp(240));
        b.setMinimumWidth(a.dp(240));
        b.setMinHeight(a.dp(46));
        b.setMinimumHeight(a.dp(46));
        b.setPadding(a.dp(32), a.dp(9), a.dp(32), a.dp(9));
        b.setClipToOutline(false);
        b.setOutlineProvider(null);
        styleHeroPlayButton(a, b, false);
        b.setOnFocusChangeListener((v, focus) -> styleHeroPlayButton(a, b, focus));
        b.addOnLayoutChangeListener(
                (v, l, t, r, bot, ol, ot, or, ob) -> {
                    int h = bot - t;
                    if (h > 0 && b.getBackground() instanceof GradientDrawable) {
                        ((GradientDrawable) b.getBackground()).setCornerRadius(h / 2f);
                    }
                });
        return b;
    }

    static void styleHeroPlayButton(MainActivity a, Button b, boolean focused) {
        boolean hadBg = b.getBackground() instanceof GradientDrawable;
        int pl = b.getPaddingLeft() > 0 ? b.getPaddingLeft() : a.dp(24);
        int pt = b.getPaddingTop() >= 0 ? b.getPaddingTop() : a.dp(9);
        int pr = b.getPaddingRight() > 0 ? b.getPaddingRight() : a.dp(24);
        int pb = b.getPaddingBottom() >= 0 ? b.getPaddingBottom() : a.dp(9);
        int h = b.getHeight() > 0 ? b.getHeight() : b.getMinimumHeight();
        GradientDrawable d = reuseOrCreatePillDrawable(b, h > 0 ? h / 2f : a.dp(23));
        if (focused) {
            d.setColor(MainActivity.WHITE);
            d.setStroke(Math.max(2, a.dp(2)), 0xffe6e8ec);
            b.setTextColor(0xff090c14);
            float scale = a.reduced ? 1f : 1.055f;
            applyButtonFocusScale(a, b, scale, 140);
            if (android.os.Build.VERSION.SDK_INT >= 21 && !TvGlassTier.isWeakTvGpu()) {
                b.setElevation(a.dp(6));
            }
        } else {
            d.setColor(0x68242b3a);
            d.setStroke(Math.max(1, a.dp(1.25f)), 0x68ffffff);
            b.setTextColor(0xfff5f5f7);
            applyButtonFocusScale(a, b, 1f, 140);
            if (android.os.Build.VERSION.SDK_INT >= 21 && !TvGlassTier.isWeakTvGpu()) {
                b.setElevation(0f);
            }
        }
        if (!hadBg) {
            b.setPadding(pl, pt, pr, pb);
        }
    }

    static List<String> collectMetaPills(Cms.Video v) {
        List<String> pills = new ArrayList<>();
        if (v.year != null && !v.year.trim().isEmpty()) pills.add(v.year.trim());
        if (v.area != null && !v.area.trim().isEmpty()) pills.add(v.area.trim());
        if (v.tag != null && !v.tag.trim().isEmpty()) {
            String[] parts = v.tag.split("[/,，、\\s]+");
            int added = 0;
            for (String p : parts) {
                String clean = p.trim();
                if (!clean.isEmpty() && !pills.contains(clean)) {
                    pills.add(clean);
                    if (++added >= 3) break;
                }
            }
        }
        if (v.remarks != null && !v.remarks.trim().isEmpty()) {
            pills.add(v.remarks.trim());
        } else if (!v.lines.isEmpty() && !v.lines.get(0).episodes.isEmpty()) {
            pills.add("共 " + v.lines.get(0).episodes.size() + " 集");
        }
        return pills;
    }

    static TextView makeGlassMetaPill(MainActivity a, String text) {
        TextView tv = a.text(text, 14, 0xf0ffffff);
        tv.setSingleLine(true);
        tv.setPadding(a.dp(11), a.dp(4), a.dp(11), a.dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(8));
        bg.setColor(0x52181c26);
        bg.setStroke(Math.max(1, a.dp(1)), 0x33ffffff);
        tv.setBackground(bg);
        return tv;
    }

    static String buildFullSynopsisMessage(Cms.Video v) {
        StringBuilder sb = new StringBuilder();
        if (v.director != null && !v.director.trim().isEmpty()) {
            sb.append("导演：").append(v.director.trim()).append("\n");
        }
        if (v.actor != null && !v.actor.trim().isEmpty()) {
            sb.append("主演：").append(v.actor.trim()).append("\n");
        }
        if (sb.length() > 0) sb.append("\n");
        sb.append(v.description == null ? "" : v.description.trim());
        return sb.toString();
    }

    static void styleAppleShelfPill(MainActivity a, Button b, boolean focused, boolean selected) {
        boolean hadBg = b.getBackground() instanceof GradientDrawable;
        GradientDrawable d = reuseOrCreatePillDrawable(b, a.dp(19));
        if (focused) {
            d.setColor(TvV17Theme.FOCUS);
            d.setStroke(Math.max(1, a.dp(1)), TvV17Theme.FOCUS_STROKE);
            b.setTextColor(TvV17Theme.FOCUS_TEXT);
            if (!TvGlassTier.isWeakTvGpu()) b.setTypeface(null, Typeface.BOLD);
            float scale = a.reduced ? 1f : 1.035f;
            applyButtonFocusScale(a, b, scale, 130);
        } else if (selected) {
            d.setColor(TvV17Theme.SELECTED_UNFOCUSED);
            d.setStroke(Math.max(1, a.dp(1)), TvV17Theme.SELECTED_UNFOCUSED_STROKE);
            b.setTextColor(TvV17Theme.TEXT);
            if (!TvGlassTier.isWeakTvGpu()) b.setTypeface(null, Typeface.BOLD);
            applyButtonFocusScale(a, b, 1f, 130);
        } else {
            d.setColor(TvV17Theme.REST_SURFACE);
            d.setStroke(Math.max(1, a.dp(1)), TvV17Theme.REST_STROKE);
            b.setTextColor(TvV17Theme.TEXT_SECONDARY);
            if (!TvGlassTier.isWeakTvGpu()) b.setTypeface(null, Typeface.NORMAL);
            applyButtonFocusScale(a, b, 1f, 130);
        }
        if (!hadBg) {
            if (TvGlassTier.isWeakTvGpu()) b.setTypeface(null, Typeface.BOLD);
            b.setPadding(a.dp(16), a.dp(7), a.dp(16), a.dp(7));
        }
    }

    static Button makeCompactShelfAction(
            MainActivity a, String label, String tag, boolean active, Runnable action) {
        final Button b = a.button(label, tag, action);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        b.setMinHeight(a.dp(34));
        b.setMinimumHeight(a.dp(34));
        b.setSelected(active);
        styleAppleShelfPill(a, b, false, active);
        b.setOnFocusChangeListener((v, focus) -> styleAppleShelfPill(a, b, focus, b.isSelected()));
        return b;
    }

    static void renderEpisodes(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int lineIndex,
            int page,
            LinearLayout panel,
            String focusTag) {
        panel.removeAllViews();
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            panel.addView(a.text("当前内容没有可选择的剧集。", 15, MainActivity.MUTED));
            return;
        }
        final int safeLineIdx = Math.max(0, Math.min(lineIndex, video.lines.size() - 1));
        Cms.Line line = video.lines.get(safeLineIdx);
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            panel.addView(a.text("当前线路暂无可播放剧集。", 15, MainActivity.MUTED));
            return;
        }
        final String safeLineName = line.name == null ? "" : line.name;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title : "";
        final SeriesScrapeStore.OverrideRecord scrapeOverride =
                SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
        final TvSeriesScraper.ScrapedLine scrapedLine =
                TvSeriesScraper.scrapeLine(rawTitle, safeLineName, line.episodes, scrapeOverride);
        final boolean descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
        final boolean sortByScraped =
                scrapeOverride != null && scrapeOverride.sortPreferenceExplicit
                        ? scrapeOverride.sortByScrapedEpisode
                        : scrapedLine.sourceOrderScrambled;
        final boolean hideSpecials = scrapeOverride != null && scrapeOverride.hideSpecials;
        final boolean hasOverrideOrScrambled =
                scrapeOverride != null || scrapedLine.sourceOrderScrambled;
        final List<Integer> orderedIndices =
                scrapedLine.orderedIndices(sortByScraped, hideSpecials, descending);
        final int totalEpisodes = orderedIndices.size();
        final int safePage = EpisodeSelection.boundPage(page, totalEpisodes);
        if (a.current != null) a.current.selection.select(safeLineName, safePage, totalEpisodes);
        WatchHistory.Entry currentBookmark = null;
        for (WatchHistory.Entry entry : a.watchHistory()) {
            if (entry != null
                    && site != null
                    && Objects.equals(entry.site, site.key)
                    && Objects.equals(entry.id, video.id)) {
                currentBookmark = entry;
                break;
            }
        }
        final String bookmarkedEpisode =
                currentBookmark != null && safeLineName.equals(currentBookmark.line)
                        ? currentBookmark.episode
                        : "";

        // 1. Minimalist Apple Line Switcher Header
        LinearLayout lineHeader = a.row();
        lineHeader.setGravity(Gravity.CENTER_VERTICAL);
        lineHeader.setPadding(0, a.dp(2), 0, a.dp(10));
        TextView lineTitle = a.text("播放线路", 15, 0xfff5f5f7);
        lineTitle.setTypeface(null, Typeface.BOLD);
        lineHeader.addView(lineTitle);
        TextView lineSub = a.text("  " + video.lines.size() + " 条线路", 14, 0x8cebebf5);
        lineHeader.addView(lineSub, new LinearLayout.LayoutParams(0, -2, 1f));
        Button prefLineBtn =
                makeCompactShelfAction(
                        a,
                        "默认线路",
                        "line-preferred",
                        false,
                        () ->
                                SourcePreferences.chooseLine(
                                        a,
                                        video,
                                        () -> {
                                            int targetIdx = SourcePreferences.lineIndex(a, video);
                                            renderEpisodes(
                                                    a, site, video, targetIdx, 0, panel, null);
                                            View epFile =
                                                    a.root.findViewWithTag("detail-episode-file");
                                            if (epFile instanceof TextView
                                                    && targetIdx < video.lines.size()
                                                    && !video.lines
                                                            .get(targetIdx)
                                                            .episodes
                                                            .isEmpty()) {
                                                String cap =
                                                        TvV17DetailScreen.formatEpisodeFileCaption(
                                                                video.lines.get(targetIdx),
                                                                video.lines
                                                                        .get(targetIdx)
                                                                        .episodes
                                                                        .get(0));
                                                ((TextView) epFile).setText(cap);
                                                epFile.setVisibility(
                                                        cap.isEmpty() ? View.GONE : View.VISIBLE);
                                            }
                                            View next =
                                                    panel.findViewWithTag(
                                                            "detail-line:" + targetIdx);
                                            if (next != null) next.requestFocus();
                                        }));
        lineHeader.addView(prefLineBtn);
        panel.addView(lineHeader, new LinearLayout.LayoutParams(-1, -2));

        CategoryFlow sources = new CategoryFlow(a, () -> {});
        sources.setTag("detail-line-buttons");
        sources.setClipChildren(false);
        sources.setClipToPadding(false);
        sources.setPadding(0, a.dp(2), 0, a.dp(10));
        panel.addView(sources, new LinearLayout.LayoutParams(-1, -2));
        for (int n = 0; n < video.lines.size(); n++) {
            final int index = n;
            final boolean selected = n == safeLineIdx;
            final Cms.Line candidateLine = video.lines.get(n);
            if (candidateLine == null) continue;
            final String candName = candidateLine.name == null ? "" : candidateLine.name;
            final java.util.List<MediaBadges.Badge> lineBadges =
                    MediaBadgeView.extractForLineOnly(a, candidateLine, null);
            final String lineSpec =
                    MediaBadges.formatDotJoined(lineBadges, MediaBadgeView.LINE_PICKER_MAX_BADGES);
            final String lineBaseLabel =
                    lineSpec.isEmpty() ? candName : (candName + " · " + lineSpec);
            final Button choice =
                    a.button(
                            selected ? "● " + lineBaseLabel : lineBaseLabel,
                            "detail-line:" + n,
                            () -> {
                                renderEpisodes(a, site, video, index, 0, panel, null);
                                View epFile = a.root.findViewWithTag("detail-episode-file");
                                if (epFile instanceof TextView
                                        && !video.lines.get(index).episodes.isEmpty()) {
                                    String cap =
                                            TvV17DetailScreen.formatEpisodeFileCaption(
                                                    video.lines.get(index),
                                                    video.lines.get(index).episodes.get(0));
                                    ((TextView) epFile).setText(cap);
                                    epFile.setVisibility(cap.isEmpty() ? View.GONE : View.VISIBLE);
                                }
                                View heroSpec = a.root.findViewWithTag("detail-spec-badges");
                                if (heroSpec instanceof ViewGroup) {
                                    MediaBadgeView.populateRow(
                                            a,
                                            (ViewGroup) heroSpec,
                                            MediaBadgeView.extractForHero(
                                                    a, video.remarks, video.lines.get(index), null),
                                            MediaBadgeView.HERO_MAX_BADGES,
                                            false,
                                            a.isTvDevice());
                                }
                                View next = panel.findViewWithTag("detail-line:" + index);
                                if (next != null) next.requestFocus();
                            });
            choice.setSelected(selected);
            choice.setSingleLine(true);
            choice.setEllipsize(TextUtils.TruncateAt.END);
            choice.setMinWidth(0);
            choice.setMinimumWidth(0);
            choice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            choice.setMinHeight(a.dp(36));
            choice.setMinimumHeight(a.dp(36));
            styleAppleShelfPill(a, choice, false, selected);
            choice.setOnKeyListener(
                    (v, keyCode, event) -> {
                        FocusMotion.key(a, v, keyCode, event);
                        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                                && (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                        || keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) {
                            lastLineHorizontalDpadTime = android.os.SystemClock.uptimeMillis();
                        }
                        return false;
                    });
            choice.setOnFocusChangeListener(
                    (view, focus) -> {
                        styleAppleShelfPill(a, choice, focus, selected);
                        if (focus
                                && a.isTvDevice()
                                && !selected
                                && android.os.SystemClock.uptimeMillis()
                                                - lastLineHorizontalDpadTime
                                        < 350L) {
                            choice.postDelayed(
                                    () -> {
                                        if (choice.hasFocus()
                                                && UiCompat.isAttached(choice)
                                                && !selected) {
                                            choice.performClick();
                                        }
                                    },
                                    120);
                        }
                    });
            sources.addView(choice);
        }

        // Hairline separator dividing Line Switcher and Episode Grid
        View divider = new View(a);
        divider.setBackgroundColor(0x1affffff);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1)));
        divLp.topMargin = a.dp(4);
        divLp.bottomMargin = a.dp(14);
        panel.addView(divider, divLp);

        // 2. Episode Section Header + Sort + Pagination Controls
        LinearLayout orderRow = a.row();
        orderRow.setGravity(Gravity.CENTER_VERTICAL);
        orderRow.setPadding(0, 0, 0, a.dp(10));

        TextView epHeader = a.text("选集", 16, 0xfff5f5f7);
        epHeader.setTypeface(null, Typeface.BOLD);
        orderRow.addView(epHeader);

        TextView count =
                a.text(
                        "   共 "
                                + totalEpisodes
                                + (scrapedLine.isVarietyLine ? " 期" : " 集")
                                + (sortByScraped ? " · 已刮削排序" : "")
                                + (scrapeOverride != null && scrapeOverride.preferRawEpisodeNames
                                        ? " · 原始名"
                                        : "")
                                + (scrapeOverride != null && scrapeOverride.episodeOffset != 0
                                        ? " · 偏移"
                                                + (scrapeOverride.episodeOffset > 0 ? "+" : "")
                                                + scrapeOverride.episodeOffset
                                        : ""),
                        12.5f,
                        0x94ebebf5);
        orderRow.addView(count, new LinearLayout.LayoutParams(0, -2, 1));

        Button scrapeEpBtn =
                makeCompactShelfAction(
                        a,
                        "剧集刮削",
                        "episodes-scrape",
                        scrapeOverride != null,
                        () ->
                                TvSeriesScrapeDialog.show(
                                        a,
                                        site,
                                        video,
                                        line,
                                        () ->
                                                renderEpisodes(
                                                        a,
                                                        site,
                                                        video,
                                                        safeLineIdx,
                                                        0,
                                                        panel,
                                                        "episodes-scrape")));
        LinearLayout.LayoutParams scrapeLp = new LinearLayout.LayoutParams(-2, a.dp(34));
        scrapeLp.rightMargin = a.dp(8);
        orderRow.addView(scrapeEpBtn, scrapeLp);

        Button order =
                makeCompactShelfAction(
                        a,
                        descending ? "↓ 倒序" : "↑ 正序",
                        "episodes-order",
                        descending,
                        () -> {
                            boolean next = !descending;
                            a.prefs.edit().putBoolean(Prefs.EPISODES_DESCENDING, next).apply();
                            renderEpisodes(a, site, video, safeLineIdx, 0, panel, "episodes-order");
                        });
        order.setContentDescription("选集排序：" + (descending ? "倒序，点击改为正序" : "正序，点击改为倒序"));
        orderRow.addView(order);
        panel.addView(orderRow, new LinearLayout.LayoutParams(-1, -2));

        final int epPageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
        int start = safePage * epPageSize, end = Math.min(start + epPageSize, totalEpisodes);

        // Apple TV segmented range pills when there are > 50 episodes
        if (totalEpisodes > epPageSize) {
            android.widget.HorizontalScrollView rangeScroll =
                    new android.widget.HorizontalScrollView(a);
            rangeScroll.setHorizontalScrollBarEnabled(false);
            rangeScroll.setClipChildren(false);
            rangeScroll.setClipToPadding(false);
            LinearLayout pages = a.row();
            pages.setGravity(Gravity.CENTER_VERTICAL);
            pages.setClipChildren(false);
            pages.setClipToPadding(false);
            pages.setPadding(0, a.dp(2), 0, a.dp(12));

            int pageCount = EpisodeSelection.pageCountFor(totalEpisodes);
            for (int p = 0; p < pageCount; p++) {
                final int targetPage = p;
                int pStartIdx = p * epPageSize;
                int pEndIdx = Math.min((p + 1) * epPageSize, totalEpisodes);
                String segLabel =
                        TvSeriesScraper.formatRangeLabel(
                                scrapedLine, orderedIndices, pStartIdx, pEndIdx);
                Button seg =
                        makeCompactShelfAction(
                                a,
                                segLabel,
                                "episodes-range:" + p,
                                p == safePage,
                                () ->
                                        renderEpisodes(
                                                a,
                                                site,
                                                video,
                                                safeLineIdx,
                                                targetPage,
                                                panel,
                                                "episodes-range:" + targetPage));
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-2, a.dp(34));
                if (p > 0) segLp.leftMargin = a.dp(8);
                pages.addView(seg, segLp);
            }

            if (safePage > 0) {
                Button prevBtn =
                        makeCompactShelfAction(
                                a,
                                "‹ 上一组",
                                "episodes-previous",
                                false,
                                () ->
                                        renderEpisodes(
                                                a,
                                                site,
                                                video,
                                                safeLineIdx,
                                                safePage - 1,
                                                panel,
                                                null));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(34));
                lp.leftMargin = a.dp(10);
                pages.addView(prevBtn, lp);
            }
            if (end < totalEpisodes) {
                Button nextBtn =
                        makeCompactShelfAction(
                                a,
                                "下一组 ›",
                                "episodes-next",
                                false,
                                () -> {
                                    renderEpisodes(
                                            a, site, video, safeLineIdx, safePage + 1, panel, null);
                                    int nextOrig = orderedIndices.get(end);
                                    View first =
                                            panel.findViewWithTag(
                                                    "episode:" + line.name + ":" + nextOrig);
                                    if (first != null) first.requestFocus();
                                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(34));
                lp.leftMargin = a.dp(8);
                pages.addView(nextBtn, lp);
            }
            Button allBtn =
                    makeCompactShelfAction(
                            a,
                            "跳组选集",
                            "episodes-all",
                            false,
                            () -> {
                                String[] labels = new String[pageCount];
                                for (int n = 0; n < pageCount; n++) {
                                    labels[n] =
                                            (n * epPageSize + 1)
                                                    + " – "
                                                    + Math.min((n + 1) * epPageSize, totalEpisodes);
                                }
                                new AppDialog.Builder(a)
                                        .setTitle("跳到选集分组")
                                        .setItems(
                                                labels,
                                                (dialog, n) ->
                                                        renderEpisodes(
                                                                a,
                                                                site,
                                                                video,
                                                                safeLineIdx,
                                                                n,
                                                                panel,
                                                                "episode:"
                                                                        + safeLineName
                                                                        + ":"
                                                                        + orderedIndices.get(
                                                                                n * epPageSize)))
                                        .setNegativeButton("取消", null)
                                        .show();
                            });
            LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(-2, a.dp(34));
            allLp.leftMargin = a.dp(8);
            pages.addView(allBtn, allLp);

            rangeScroll.addView(pages, new FrameLayout.LayoutParams(-2, -2));
            panel.addView(rangeScroll, new LinearLayout.LayoutParams(-1, -2));
        }

        int width = panel.getWidth() - panel.getPaddingLeft() - panel.getPaddingRight();
        // The full-page legacy layout can build before measurement. Dialogs enter only after
        // their actual inner content width is known.
        if (width <= 0) width = a.windowWidth() - a.dp(96);
        TvCompactEpisodeGrid compact =
                TvCompactEpisodeGrid.forPage(
                        a, scrapedLine, orderedIndices, start, end, hasOverrideOrScrambled);
        final int columns = compact == null ? episodeColumns(a, width) : compact.columns;
        Object batchToken = new Object();
        panel.setTag(batchToken);
        LinearLayout cells = a.vertical();
        cells.setClipChildren(false);
        cells.setClipToPadding(false);
        panel.addView(cells, new LinearLayout.LayoutParams(-1, -2));
        if (compact == null)
            cells.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or, ob) -> {
                        if (r - l <= 0 || r - l == or - ol || episodeColumns(a, r - l) == columns)
                            return;
                        v.post(
                                () -> {
                                    if (panel.getTag() != batchToken
                                            || !v.isAttachedToWindow()
                                            || episodeColumns(a, v.getWidth()) == columns) return;
                                    View current = panel.findFocus();
                                    String keep =
                                            current != null && current.getTag() instanceof String
                                                    ? (String) current.getTag()
                                                    : null;
                                    renderEpisodes(
                                            a, site, video, safeLineIdx, safePage, panel, keep);
                                    View target = keep == null ? null : panel.findViewWithTag(keep);
                                    if (target != null && !target.hasFocus()) target.requestFocus();
                                });
                    });
        appendEpisodeCells(
                a,
                site,
                video,
                line,
                scrapedLine,
                orderedIndices,
                hasOverrideOrScrambled,
                bookmarkedEpisode,
                start,
                end,
                columns,
                compact,
                cells,
                panel,
                batchToken,
                a.generation,
                focusTag);
        if ("episodes-order".equals(focusTag)) {
            order.requestFocus();
        } else if ("episodes-scrape".equals(focusTag)) {
            scrapeEpBtn.requestFocus();
        } else if (focusTag != null && focusTag.startsWith("episodes-range:")) {
            View seg = panel.findViewWithTag(focusTag);
            if (seg != null) seg.requestFocus();
        }
    }

    static int episodeColumns(MainActivity host, int innerWidthPx) {
        android.util.DisplayMetrics metrics = host.getResources().getDisplayMetrics();
        float summaryPx =
                TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP, TvEpisodeFocusCard.SUMMARY_SP, metrics);
        return computeColumnsPerRow(innerWidthPx, metrics.density, summaryPx);
    }

    /** Target 5 compact thumbnail cards per row on standard TV widths while adapting gracefully on smaller screens. */
    static int computeColumnsPerRow(int innerWidthPx, float density, float summaryPx) {
        int minCard =
                Math.max(
                        Math.round(148 * density),
                        Math.round(16 * density) + (int) Math.ceil(10 * summaryPx));
        // Each inner edge of a card contributes 5dp. Round per edge exactly as LayoutParams does.
        int gap = 2 * Math.round(5 * density);
        return Math.max(
                1, Math.min(5, (Math.max(0, innerWidthPx) + gap) / Math.max(1, minCard + gap)));
    }

    static View episodeCard(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            int originalIndex,
            Cms.Episode episode,
            TvSeriesScraper.ScrapedEpisode scraped,
            boolean scrapedOrder,
            String bookmarkedEpisode,
            boolean inPicker,
            TvCompactEpisodeGrid compact,
            View.OnFocusChangeListener onFocus) {
        boolean bookmarked =
                bookmarkedEpisode != null
                        && !bookmarkedEpisode.isEmpty()
                        && bookmarkedEpisode.equals(episode.name);
        String[] parts =
                TvSeriesScraper.formatGridEpisodeCardParts(
                        scraped, compact != null && bookmarked, scrapedOrder);
        String lineName = line.name == null ? "" : line.name;
        String tag = "episode:" + lineName + ":" + originalIndex;
        Runnable play =
                () -> {
                    if (inPicker && a.appDialog != null) a.appDialog.dismiss();
                    PlaybackControls controls = a.playbackControls;
                    if (inPicker
                            && controls != null
                            && controls.video == video
                            && a.playbackLayer != null) {
                        PlaybackControls.markSleepTimerInPlaceSwitch();
                        a.changeEpisode(site, video, line, episode, 0);
                    } else {
                        a.resumeAt = 0;
                        a.resolvePlayer(site, video, line, episode);
                    }
                };
        View card;
        if (compact != null) {
            card = compact.button(a, tag, episode.name, parts, bookmarked, play);
        } else {
            TvEpisodeFocusCard rich = new TvEpisodeFocusCard(a, site, video, line);
            String state = bookmarked ? "上次观看" : "";
            if (!parts[1].isEmpty()) state = state.isEmpty() ? parts[1] : state + " · " + parts[1];
            rich.setTag(tag);
            rich.bindEpisode(episode, scraped, parts[0], state);
            rich.setOnClickListener(v -> play.run());
            card = rich;
        }
        card.setId(View.generateViewId());
        card.setOnFocusChangeListener(
                (v, focused) -> {
                    if (compact != null)
                        TvCompactEpisodeGrid.style(a, (Button) v, parts, focused, bookmarked);
                    if (focused && a.current != null) {
                        a.current.focus = (String) card.getTag();
                        a.current.episodeFocus = originalIndex;
                        a.current.episodeFocusLine = lineName;
                    }
                    if (onFocus != null) onFocus.onFocusChange(v, focused);
                });
        return card;
    }

    /**
     * Horizontal episode grid row that disables baseline alignment and synchronously equalizes all
     * card heights during both measure and layout so mixed 1/2/3-line titles align on exact top
     * and bottom edges inside both the detail shelf and {@link TvDetailHost#showEpisodesDialog}.
     */
    static final class EqualHeightEpisodeRow extends LinearLayout {
        private int resolvedCardHeightPx;

        EqualHeightEpisodeRow(MainActivity a) {
            super(a);
            setOrientation(HORIZONTAL);
            setBaselineAligned(false);
            setGravity(Gravity.TOP);
            setClipChildren(false);
            setClipToPadding(false);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            int maxCardH = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                if ((ch instanceof TvEpisodeFocusCard || ch instanceof Button)
                        && ch.getMeasuredHeight() > maxCardH) {
                    maxCardH = ch.getMeasuredHeight();
                }
            }
            resolvedCardHeightPx = maxCardH;
            if (maxCardH <= 0) return;
            int maxRowSpanH = 0;
            for (int i = 0; i < count; i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                if (ch.getMeasuredHeight() != maxCardH) {
                    int childWSpec =
                            MeasureSpec.makeMeasureSpec(
                                    Math.max(0, ch.getMeasuredWidth()), MeasureSpec.EXACTLY);
                    int childHSpec = MeasureSpec.makeMeasureSpec(maxCardH, MeasureSpec.EXACTLY);
                    ch.measure(childWSpec, childHSpec);
                }
                int vertMargins = 0;
                ViewGroup.LayoutParams rawLp = ch.getLayoutParams();
                if (rawLp instanceof MarginLayoutParams) {
                    MarginLayoutParams mlp = (MarginLayoutParams) rawLp;
                    vertMargins = mlp.topMargin + mlp.bottomMargin;
                }
                int span = maxCardH + vertMargins;
                if (span > maxRowSpanH) maxRowSpanH = span;
            }
            int finalH =
                    resolveSize(
                            maxRowSpanH + getPaddingTop() + getPaddingBottom(), heightMeasureSpec);
            setMeasuredDimension(getMeasuredWidth(), finalH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int cardH = resolvedCardHeightPx;
            int x = getPaddingLeft();
            int padTop = getPaddingTop();
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                int lm = 0;
                int tm = 0;
                int rm = 0;
                ViewGroup.LayoutParams rawLp = ch.getLayoutParams();
                if (rawLp instanceof MarginLayoutParams) {
                    MarginLayoutParams mlp = (MarginLayoutParams) rawLp;
                    lm = mlp.leftMargin;
                    tm = mlp.topMargin;
                    rm = mlp.rightMargin;
                }
                int childW = Math.max(0, ch.getMeasuredWidth());
                int childH = cardH > 0 ? cardH : ch.getMeasuredHeight();
                x += lm;
                int childTop = padTop + tm;
                ch.layout(x, childTop, x + childW, childTop + childH);
                x += childW + rm;
            }
        }
    }

    static void appendEpisodeCells(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            TvSeriesScraper.ScrapedLine scrapedLine,
            List<Integer> orderedIndices,
            boolean hasOverrideOrScrambled,
            String bookmarkedEpisode,
            int start,
            int end,
            int columns,
            TvCompactEpisodeGrid compact,
            LinearLayout cells,
            LinearLayout panel,
            Object token,
            int ticket,
            String focusTag) {
        if (ticket != a.generation || panel.getTag() != token) return;
        int batchSize = columns * 4;
        int stop = Math.min(end, start + batchSize);
        // Make a previously selected card available before the dialog's initial focus pass.
        // Remaining cards can still be laid out in later frames.
        if (focusTag != null && focusTag.startsWith("episode:")) {
            for (int i = stop; i < end; i++) {
                if (focusTag.equals("episode:" + line.name + ":" + orderedIndices.get(i))) {
                    stop = Math.min(end, start + ((i - start) / columns + 1) * columns);
                    break;
                }
            }
        }
        final int nextStart = stop;
        LinearLayout row = null;
        for (int i = start; i < stop; i++) {
            int col = (i - start) % columns;
            if (col == 0) {
                row = new EqualHeightEpisodeRow(a);
                cells.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int originalIndex = orderedIndices.get(i);
            final Cms.Episode episode = line.episodes.get(originalIndex);
            final TvSeriesScraper.ScrapedEpisode scrapedEp =
                    scrapedLine.atSourceIndex(originalIndex);
            View card =
                    episodeCard(
                            a,
                            site,
                            video,
                            line,
                            originalIndex,
                            episode,
                            scrapedEp,
                            hasOverrideOrScrambled,
                            bookmarkedEpisode,
                            panel instanceof TvEpisodePickerView.Grid,
                            compact,
                            null);
            LinearLayout.LayoutParams cell =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cell.setMargins(
                    col == 0 ? 0 : a.dp(5), a.dp(5), col == columns - 1 ? 0 : a.dp(5), a.dp(6));
            row.addView(card, cell);
            if (focusTag != null && focusTag.equals(card.getTag())) card.requestFocus();
        }
        if (row != null) {
            int rem = (stop - start) % columns;
            if (rem > 0) {
                for (int n = rem; n < columns; n++) {
                    View spacer = new View(a);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
                    sp.setMargins(
                            n == 0 ? 0 : a.dp(5), a.dp(5), n == columns - 1 ? 0 : a.dp(5), a.dp(6));
                    row.addView(spacer, sp);
                }
            }
        }
        if (stop < end)
            cells.postOnAnimation(
                    () ->
                            appendEpisodeCells(
                                    a,
                                    site,
                                    video,
                                    line,
                                    scrapedLine,
                                    orderedIndices,
                                    hasOverrideOrScrambled,
                                    bookmarkedEpisode,
                                    nextStart,
                                    end,
                                    columns,
                                    compact,
                                    cells,
                                    panel,
                                    token,
                                    ticket,
                                    focusTag));
        else if (!panel.hasFocus()
                && a.current != null
                && a.current.focus != null
                && a.current.focus.startsWith("episode:")) {
            View focus = a.getCurrentFocus();
            Object tag = focus == null ? null : focus.getTag();
            if (focus == null || "detail-play".equals(tag) || "detail-back".equals(tag)) {
                View saved = panel.findViewWithTag(a.current.focus);
                if (saved != null) saved.requestFocus();
            }
        }
    }

    static final class RelatedSeasons {
        final int currentSeasonNumber;
        final List<Integer> seasonNumbers;
        final Map<Integer, Cms.Video> videosBySeason;
        final Map<Integer, String> labelsBySeason;

        RelatedSeasons(
                int currentSeasonNumber,
                List<Integer> seasonNumbers,
                Map<Integer, Cms.Video> videosBySeason,
                Map<Integer, String> labelsBySeason) {
            this.currentSeasonNumber = currentSeasonNumber;
            this.seasonNumbers = seasonNumbers;
            this.videosBySeason = videosBySeason;
            this.labelsBySeason = labelsBySeason;
        }

        int count() {
            return seasonNumbers == null ? 0 : seasonNumbers.size();
        }
    }

    static String extractMainSeriesPrefix(String title) {
        if (title == null) return "";
        String t = title.trim();
        if (t.isEmpty()) return "";
        String[] parts = t.split("[\\s:：·—\\-]+", 2);
        if (parts.length >= 2) {
            String p = parts[0].trim();
            if (p.length() >= 2) return p;
        }
        return t;
    }

    private static String normalizeSeasonKey(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]", "")
                .trim();
    }

    private static String extractArcSubtitle(String fullTitle, String prefix) {
        if (fullTitle == null) return "";
        String t = fullTitle.trim();
        if (prefix != null && !prefix.isEmpty() && t.startsWith(prefix)) {
            t = t.substring(prefix.length()).trim();
            t = t.replaceFirst("^[\\s:：·—\\-]+", "").trim();
        }
        return t;
    }

    static RelatedSeasons aggregateRelatedSeasons(
            Cms.Video currentVideo,
            List<Cms.Video> candidates,
            List<TvTmdbArtworkClient.SeasonSpan> tmdbSpans) {
        if (currentVideo == null || currentVideo.title == null || candidates == null || candidates.isEmpty()) {
            return null;
        }
        MobileDetailScreen.SeasonMeta curMeta = MobileDetailScreen.parseSeasonMeta(currentVideo.title);
        String baseTitle = curMeta.baseTitle == null ? "" : curMeta.baseTitle.trim();
        String baseKey = normalizeSeasonKey(baseTitle);
        String mainPrefix = extractMainSeriesPrefix(baseTitle);
        String prefixKey = normalizeSeasonKey(mainPrefix);
        if (baseKey.isEmpty()) return null;

        int curSeason = curMeta.seasonNumber;
        String curLabel = curMeta.seasonLabel;
        if (!curMeta.explicit && tmdbSpans != null && !tmdbSpans.isEmpty()) {
            int arcS = TvTmdbArtworkClient.matchSeasonByArcName(currentVideo.title, tmdbSpans);
            if (arcS > 0) {
                curSeason = arcS;
                String sub = extractArcSubtitle(currentVideo.title, mainPrefix);
                curLabel = sub.isEmpty() ? ("第" + arcS + "季") : ("第" + arcS + "季 · " + sub);
            }
        }

        final Map<Integer, Cms.Video> bySeason = new TreeMap<>();
        final Map<Integer, String> labels = new TreeMap<>();
        bySeason.put(curSeason, currentVideo);
        labels.put(curSeason, curLabel);

        boolean curIsMovie = currentVideo.title.contains("剧场版") || currentVideo.title.contains("电影");
        for (Cms.Video cand : candidates) {
            if (cand == null || cand.title == null) continue;
            if (!curIsMovie && (cand.title.contains("剧场版") || cand.title.contains("大电影") || cand.title.contains("OVA"))) {
                continue;
            }
            MobileDetailScreen.SeasonMeta candMeta = MobileDetailScreen.parseSeasonMeta(cand.title);
            String candKey = normalizeSeasonKey(candMeta.baseTitle);
            boolean exactBase = baseKey.equals(candKey);
            boolean prefixMatch =
                    !prefixKey.isEmpty()
                            && prefixKey.length() >= 2
                            && (candKey.equals(prefixKey) || candKey.startsWith(prefixKey));
            if (!exactBase && !prefixMatch) continue;

            int candSeason = 0;
            String candLabel = "";
            if (candMeta.explicit) {
                candSeason = candMeta.seasonNumber;
                candLabel = candMeta.seasonLabel;
            } else if (tmdbSpans != null && !tmdbSpans.isEmpty()) {
                int arcS = TvTmdbArtworkClient.matchSeasonByArcName(cand.title, tmdbSpans);
                if (arcS > 0) {
                    candSeason = arcS;
                    String sub = extractArcSubtitle(cand.title, mainPrefix);
                    candLabel = sub.isEmpty() ? ("第" + arcS + "季") : ("第" + arcS + "季 · " + sub);
                } else if (candKey.equals(prefixKey)) {
                    candSeason = 1;
                    candLabel = "第1季";
                }
            } else if (exactBase && curMeta.explicit) {
                candSeason = 1;
                candLabel = "第1季";
            }

            if (candSeason <= 0) continue;
            if (!bySeason.containsKey(candSeason)) {
                bySeason.put(candSeason, cand);
                labels.put(candSeason, candLabel);
            }
        }
        if (bySeason.size() < 2) return null;
        return new RelatedSeasons(curSeason, new ArrayList<>(bySeason.keySet()), bySeason, labels);
    }

    static void discoverTvRelatedSeasons(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final View anchor,
            final MainActivity.Done<RelatedSeasons> onFound) {
        if (a == null || site == null || currentVideo == null || anchor == null || onFound == null)
            return;
        if (TvCuratedHome.isCuratedSite(site) || "cast".equals(site.key)) return;
        final MobileDetailScreen.SeasonMeta curMeta =
                MobileDetailScreen.parseSeasonMeta(currentVideo.title);
        if (!curMeta.explicit && !ImmersivePoster.likelySeries(currentVideo)) return;
        final String baseTitle = curMeta.baseTitle == null ? "" : curMeta.baseTitle.trim();
        final String baseKey = normalizeSeasonKey(baseTitle);
        if (baseKey.isEmpty()) return;
        final String mainPrefix = extractMainSeriesPrefix(baseTitle);
        final int ticket = a.generation;
        final TvSearchContext searchScope =
                new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        anchor.postDelayed(
                () -> {
                    if (a.isFinishing() || a.isDestroyed() || ticket != a.generation) return;
                    a.submitPage(
                            () -> {
                                try {
                                    List<Cms.Video> combined = new ArrayList<>();
                                    String primaryQuery =
                                            (!mainPrefix.isEmpty() && !mainPrefix.equals(baseTitle))
                                                    ? mainPrefix
                                                    : baseTitle;
                                    List<Cms.Video> foundPrimary =
                                            TvNativeCheckClient.fetchPage(
                                                            a, searchScope, site, primaryQuery, 1)
                                                    .videos;
                                    if (foundPrimary != null) combined.addAll(foundPrimary);
                                    if (!primaryQuery.equals(baseTitle)) {
                                        List<Cms.Video> foundBase =
                                                TvNativeCheckClient.fetchPage(
                                                                a, searchScope, site, baseTitle, 1)
                                                        .videos;
                                        if (foundBase != null) combined.addAll(foundBase);
                                    }
                                    if (combined.isEmpty()) return;

                                    List<TvTmdbArtworkClient.SeasonSpan> tmdbSpans =
                                            java.util.Collections.emptyList();
                                    if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                                        TvTmdbArtworkClient.ArtworkResult art =
                                                TvTmdbArtworkClient.resolveArtwork(
                                                        a,
                                                        currentVideo,
                                                        primaryQuery,
                                                        currentVideo.year,
                                                        true,
                                                        null);
                                        if (art != null && art.seasonSpans != null) {
                                            tmdbSpans = art.seasonSpans;
                                        }
                                    }
                                    final RelatedSeasons result =
                                            aggregateRelatedSeasons(currentVideo, combined, tmdbSpans);
                                    if (result == null) return;
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || a.isDestroyed()
                                                        || ticket != a.generation) return;
                                                try {
                                                    onFound.accept(result);
                                                } catch (Throwable ignored) {
                                                }
                                            });
                                } catch (Throwable ignored) {
                                }
                            });
                },
                450);
    }

    static void showTvSeasonsPopup(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final RelatedSeasons seasons,
            final boolean fromPlayback) {
        if (a == null
                || site == null
                || currentVideo == null
                || seasons == null
                || seasons.count() < 2) {
            return;
        }
        String[] items = new String[seasons.seasonNumbers.size()];
        for (int i = 0; i < seasons.seasonNumbers.size(); i++) {
            Integer sNum = seasons.seasonNumbers.get(i);
            Cms.Video target = seasons.videosBySeason.get(sNum);
            String label = seasons.labelsBySeason.get(sNum);
            boolean active =
                    (target != null && Objects.equals(target.id, currentVideo.id))
                            || (sNum != null && sNum == seasons.currentSeasonNumber);
            items[i] = active ? ("● " + label + "（当前）") : label;
        }
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle("选择季数")
                .setItems(
                        items,
                        (dialog, which) -> {
                            if (which < 0 || which >= seasons.seasonNumbers.size()) return;
                            Integer sNum = seasons.seasonNumbers.get(which);
                            Cms.Video targetVid = seasons.videosBySeason.get(sNum);
                            if (targetVid == null
                                    || Objects.equals(targetVid.id, currentVideo.id)) {
                                return;
                            }
                            if (fromPlayback) {
                                PlaybackController.releasePlayer(a);
                                if (a.current != null && a.current.player && !a.back.isEmpty()) {
                                    a.current = a.back.pop();
                                }
                                a.open(
                                        new MainActivity.Screen(
                                                () -> a.detail(site, targetVid, null)),
                                        false);
                            } else {
                                show(a, site, targetVid, null);
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static void populateTvRelatedSeasons(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final LinearLayout seasonPanel) {
        populateTvRelatedSeasons(a, site, currentVideo, seasonPanel, null);
    }

    static void populateTvRelatedSeasons(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final LinearLayout seasonPanel,
            final MainActivity.Done<Integer> onSeasonCount) {
        if (seasonPanel == null) return;
        discoverTvRelatedSeasons(
                a,
                site,
                currentVideo,
                seasonPanel,
                seasons -> {
                    seasonPanel.removeAllViews();
                    a.gap(seasonPanel, 10);
                    CategoryFlow flow = new CategoryFlow(a, () -> {});
                    flow.setTag("detail-season-buttons");
                    flow.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
                    seasonPanel.addView(flow, new LinearLayout.LayoutParams(-1, -2));
                    for (final Integer sNum : seasons.seasonNumbers) {
                        final Cms.Video targetVid = seasons.videosBySeason.get(sNum);
                        String sLabel = seasons.labelsBySeason.get(sNum);
                        boolean active =
                                Objects.equals(targetVid.id, currentVideo.id)
                                        || sNum == seasons.currentSeasonNumber;
                        Button btn =
                                a.button(
                                        sLabel,
                                        "detail-season:" + sNum,
                                        () -> {
                                            if (!Objects.equals(targetVid.id, currentVideo.id)) {
                                                show(a, site, targetVid, null);
                                            }
                                        });
                        btn.setSingleLine(true);
                        btn.setMinWidth(0);
                        btn.setMinimumWidth(0);
                        btn.setMinHeight(a.dp(36));
                        btn.setMinimumHeight(a.dp(36));
                        btn.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
                        if (active) {
                            btn.setBackground(a.bg(0xff465c76, 10));
                            btn.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
                            btn.setOnFocusChangeListener(
                                    (v, f) -> {
                                        FocusMotion.style(
                                                a,
                                                btn,
                                                f,
                                                0xff465c76,
                                                MainActivity.WHITE,
                                                10,
                                                MainActivity.WHITE,
                                                MainActivity.DARK,
                                                true,
                                                1.02f);
                                        btn.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
                                    });
                        }
                        flow.addView(btn);
                    }
                    if (onSeasonCount != null) {
                        try {
                            onSeasonCount.accept(seasons.count());
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }
}
