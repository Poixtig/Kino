// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Interactive TV in-series scraping & episode-correction hub. Works uniformly for ALL resources
 * (subscription CMS/plugins, cloud drives, AList, Emby, and local USB drives) and can be launched
 * from either the TV Detail Screen or the Player menu.
 */
final class TvSeriesScrapeDialog {

    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();

    private static final int[] OFFSET_PRESETS = {-24, -12, -3, -2, -1, 0, 1, 2, 3, 12, 24, 36, 50};

    static final class MediaCandidate {
        final String source; // "douban" or "bangumi"
        final String subjectId;
        final String kind; // "tv" or "movie"
        final String title;
        final String year;
        final double score;
        final int totalEpisodes;
        final String posterUrl;
        final String synopsis;

        MediaCandidate(
                String source,
                String subjectId,
                String kind,
                String title,
                String year,
                double score,
                int totalEpisodes,
                String posterUrl,
                String synopsis) {
            this.source = source;
            this.subjectId = subjectId;
            this.kind = kind;
            this.title = title;
            this.year = year;
            this.score = score;
            this.totalEpisodes = totalEpisodes;
            this.posterUrl = posterUrl;
            this.synopsis = synopsis;
        }

        String displayLabel() {
            String src = "bangumi".equals(source) ? "Bangumi" : "豆瓣";
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(src).append("] ").append(title);
            if (!year.isEmpty()) sb.append(" (").append(year).append(")");
            if (score > 0.1) sb.append(String.format(Locale.US, " · %.1f分", score));
            if (totalEpisodes > 0) sb.append(" · ").append(totalEpisodes).append("集");
            return sb.toString();
        }
    }

    private TvSeriesScrapeDialog() {}

    static void show(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Runnable onUpdated) {
        if (a == null || video == null) return;
        showUnifiedManualScrapeModal(a, site, video, activeLine, onUpdated);
    }

    static void showUnifiedManualScrapeModal(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Runnable onUpdated) {
        if (a == null || video == null) return;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title.trim() : "";
        final SeriesScrapeStore.OverrideRecord existing =
                SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
        final SeriesScrapeStore.OverrideRecord record =
                existing != null ? existing : new SeriesScrapeStore.OverrideRecord();
        final TvSeriesScraper.ParsedScrapeQuery initialParsed =
                TvSeriesScraper.parseScrapeQuery(
                        !record.matchedTitle.isEmpty() ? record.matchedTitle : rawTitle);
        final int inferredSeason =
                initialParsed.seasonNumber > 0
                        ? initialParsed.seasonNumber
                        : TvSeriesScraper.inferVideoSeasonNumber(video);
        final String defaultQuery =
                !initialParsed.baseTitle.isEmpty()
                        ? initialParsed.baseTitle
                        : TvSeriesScraper.cleanWorkTitle(rawTitle);
        final int[] activeSeasonFilter = {inferredSeason};

        LinearLayout root = a.vertical();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(4));

        // 1. Search bar row: [input + QR] + [搜索]
        LinearLayout searchRow = a.row();
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setClipChildren(false);
        searchRow.setClipToPadding(false);

        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入片名关键词（TMDB 精准刮削）");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x26ffffff, 12));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, -2, 1f);
        inLp.rightMargin = a.dp(10);
        searchRow.addView(TvQrInputHelper.wrap(a, input, "手动刮削关键词"), inLp);

        final android.widget.Button searchBtn = new android.widget.Button(a);
        searchBtn.setText("搜索");
        searchBtn.setAllCaps(false);
        searchBtn.setTextSize(13.5f);
        searchBtn.setTextColor(MainActivity.WHITE);
        searchBtn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        DetailScreen.styleGlassButton(a, searchBtn, false, false);
        searchBtn.setOnFocusChangeListener((v, hasFocus) -> DetailScreen.styleGlassButton(a, searchBtn, hasFocus, false));
        searchRow.addView(searchBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));

        // 2. Filter tabs: [全部] [剧集] [电影] (TMDB-only, monochrome frosted glass)
        LinearLayout filterRow = a.row();
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams filterRowLp = new LinearLayout.LayoutParams(-1, -2);
        filterRowLp.topMargin = a.dp(10);
        filterRowLp.bottomMargin = a.dp(8);
        final String[] filterKeys = {"all", "tv", "movie"};
        final String[] filterLabels = {"全部", "剧集", "电影"};
        final String[] activeFilter = {"all"};
        final android.widget.Button[] filterBtns = new android.widget.Button[filterKeys.length];
        final List<MediaCandidate> allCandidates = new ArrayList<>();
        final LinearLayout listContainer = a.vertical();
        final TextView statusTv = a.text("正在检索 TMDB…", 13f, 0xffc7cdd8);
        statusTv.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(6));
        final AppDialog[] dlgRef = {null};

        final Runnable[] renderListRef = {null};
        final Runnable refreshFilterStyles = () -> {
            for (int i = 0; i < filterKeys.length; i++) {
                boolean selected = filterKeys[i].equals(activeFilter[0]);
                boolean focused = filterBtns[i].hasFocus();
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(a.dp(18));
                if (focused) {
                    bg.setColor(0xffffffff);
                    bg.setStroke(a.dp(2), 0xffffffff);
                    filterBtns[i].setTextColor(0xff090c14);
                } else if (selected) {
                    bg.setColor(0x42ffffff);
                    bg.setStroke(a.dp(1), 0xb8ffffff);
                    filterBtns[i].setTextColor(0xffffffff);
                } else {
                    bg.setColor(0x1affffff);
                    bg.setStroke(a.dp(1), 0x2cffffff);
                    filterBtns[i].setTextColor(0xffcbd2dd);
                }
                filterBtns[i].setBackground(bg);
            }
        };

        for (int i = 0; i < filterKeys.length; i++) {
            final int idx = i;
            android.widget.Button b = new android.widget.Button(a);
            b.setText(filterLabels[i]);
            b.setAllCaps(false);
            b.setTextSize(12.5f);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(a.dp(13), a.dp(6), a.dp(13), a.dp(6));
            b.setOnClickListener(v -> {
                activeFilter[0] = filterKeys[idx];
                refreshFilterStyles.run();
                if (renderListRef[0] != null) renderListRef[0].run();
            });
            b.setOnFocusChangeListener((v, f) -> refreshFilterStyles.run());
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) bLp.leftMargin = a.dp(6);
            filterRow.addView(b, bLp);
            filterBtns[i] = b;
        }
        final android.widget.Button seasonChipBtn = new android.widget.Button(a);
        seasonChipBtn.setAllCaps(false);
        seasonChipBtn.setTextSize(12f);
        seasonChipBtn.setMinHeight(0);
        seasonChipBtn.setMinimumHeight(0);
        seasonChipBtn.setMinWidth(0);
        seasonChipBtn.setMinimumWidth(0);
        seasonChipBtn.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
        final Runnable refreshSeasonChip = () -> {
            int sNum = activeSeasonFilter[0];
            if (sNum > 0) {
                seasonChipBtn.setVisibility(android.view.View.VISIBLE);
                seasonChipBtn.setText("第 " + sNum + " 季 ×");
                boolean focused = seasonChipBtn.hasFocus();
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(a.dp(18));
                if (focused) {
                    bg.setColor(0xffffffff);
                    bg.setStroke(a.dp(2), 0xffffffff);
                    seasonChipBtn.setTextColor(0xff090c14);
                } else {
                    bg.setColor(0x36ffffff);
                    bg.setStroke(a.dp(1), 0x99ffffff);
                    seasonChipBtn.setTextColor(0xffffffff);
                }
                seasonChipBtn.setBackground(bg);
            } else {
                seasonChipBtn.setVisibility(android.view.View.GONE);
            }
        };
        seasonChipBtn.setOnFocusChangeListener((v, f) -> refreshSeasonChip.run());
        LinearLayout.LayoutParams sChipLp = new LinearLayout.LayoutParams(-2, -2);
        sChipLp.leftMargin = a.dp(12);
        filterRow.addView(seasonChipBtn, sChipLp);
        refreshSeasonChip.run();
        refreshFilterStyles.run();
        root.addView(filterRow, filterRowLp);
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        // 3. Scrollable rich candidate list
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        listContainer.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(4));
        scroll.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, a.dp(340));
        root.addView(scroll, scrollLp);

        renderListRef[0] = () -> {
            listContainer.removeAllViews();
            List<MediaCandidate> filtered = new ArrayList<>();
            for (MediaCandidate c : allCandidates) {
                if ("all".equals(activeFilter[0])) {
                    filtered.add(c);
                } else if ("movie".equals(activeFilter[0]) && "movie".equals(c.kind)) {
                    filtered.add(c);
                } else if ("tv".equals(activeFilter[0]) && !"movie".equals(c.kind)) {
                    filtered.add(c);
                }
            }
            if (filtered.isEmpty()) {
                if (allCandidates.isEmpty() && !TvTmdbArtworkClient.hasValidApiKey(a)) {
                    statusTv.setText("未配置 TMDB API Key，请先在「设置 → 刮削与海报」配置后使用");
                } else {
                    statusTv.setText(allCandidates.isEmpty()
                            ? "未检索到 TMDB 匹配作品，请缩短或修改关键词后点击「搜索」"
                            : "当前分类下无匹配项（全部 " + allCandidates.size() + " 条）");
                }
                statusTv.setVisibility(android.view.View.VISIBLE);
                return;
            }
            statusTv.setText("共 " + filtered.size() + " 条（TMDB）· 点击即应用");
            statusTv.setVisibility(android.view.View.VISIBLE);
            for (int i = 0; i < filtered.size(); i++) {
                final MediaCandidate cand = filtered.get(i);
                boolean isCurrent = !record.subjectId.isEmpty()
                        && record.subjectId.equals(cand.subjectId)
                        && record.metadataSource.equals(cand.source);
                LinearLayout row = a.row();
                row.setFocusable(true);
                row.setClickable(true);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
                android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
                cardBg.setColor(isCurrent ? 0x2cffffff : 0x14ffffff);
                cardBg.setCornerRadius(a.dp(10));
                cardBg.setStroke(a.dp(1), isCurrent ? 0x88ffffff : 0x24ffffff);
                row.setBackground(cardBg);
                row.setOnFocusChangeListener((v, hasFocus) -> {
                    cardBg.setColor(hasFocus ? 0x38ffffff : (isCurrent ? 0x2cffffff : 0x14ffffff));
                    cardBg.setStroke(a.dp(hasFocus ? 2 : 1), hasFocus ? 0xffffffff : (isCurrent ? 0x88ffffff : 0x24ffffff));
                    v.setScaleX(hasFocus ? 1.012f : 1f);
                    v.setScaleY(hasFocus ? 1.012f : 1f);
                });

                android.widget.ImageView posterView = new android.widget.ImageView(a);
                posterView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                android.graphics.drawable.GradientDrawable posterBg = new android.graphics.drawable.GradientDrawable();
                posterBg.setColor(0xff1b2130);
                posterBg.setCornerRadius(a.dp(6));
                posterView.setBackground(posterBg);
                posterView.setClipToOutline(true);
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(52), a.dp(74));
                pLp.rightMargin = a.dp(12);
                row.addView(posterView, pLp);
                if (cand.posterUrl != null && !cand.posterUrl.isEmpty()) {
                    ImageLoader.loadPosterBitmap(a, cand.posterUrl, a.dp(52), a.dp(74), a.generation, bmp -> {
                        if (bmp != null && !bmp.isRecycled()) posterView.setImageBitmap(bmp);
                    });
                }

                LinearLayout infoCol = a.vertical();
                String titleStr = cand.title + (isCurrent ? "  [当前]" : "");
                TextView titleTv = a.text(titleStr, 15f, isCurrent ? 0xff7dd3fc : 0xffffffff);
                titleTv.setTypeface(Typeface.DEFAULT_BOLD);
                titleTv.setMaxLines(1);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                infoCol.addView(titleTv);

                String srcLabel = "tmdb".equals(cand.source) ? "TMDB"
                        : ("bangumi".equals(cand.source) ? "Bangumi" : "豆瓣");
                String kindLabel = "movie".equals(cand.kind) ? "电影"
                        : ("anime".equals(cand.kind) ? "动漫" : "剧集");
                StringBuilder meta = new StringBuilder(srcLabel).append(" · ").append(kindLabel);
                if (!cand.year.isEmpty()) meta.append(" · ").append(cand.year);
                if (cand.score > 0.1) meta.append(" · ★ ").append(String.format(Locale.US, "%.1f", cand.score));
                if (cand.totalEpisodes > 0) meta.append(" · ").append(cand.totalEpisodes).append("集");
                int wantS = activeSeasonFilter[0];
                if (wantS > 0) {
                    if ("tmdb".equals(cand.source) && !"movie".equals(cand.kind)) {
                        meta.append(" · 自动定位第").append(wantS).append("季");
                    } else if (TvSeriesScraper.parseScrapeQuery(cand.title).seasonNumber == wantS) {
                        meta.append(" · 匹配第").append(wantS).append("季");
                    }
                }
                TextView metaTv = a.text(meta.toString(), 12.2f, 0xff9fb0c8);
                metaTv.setPadding(0, a.dp(3), 0, 0);
                infoCol.addView(metaTv);

                if (cand.synopsis != null && !cand.synopsis.isEmpty()) {
                    TextView synTv = a.text(cand.synopsis, 11.8f, 0xbbcbd5e1);
                    synTv.setMaxLines(2);
                    synTv.setEllipsize(TextUtils.TruncateAt.END);
                    synTv.setPadding(0, a.dp(3), 0, 0);
                    infoCol.addView(synTv);
                }

                row.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1f));
                row.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    if ("tmdb".equals(cand.source) && !"movie".equals(cand.kind)) {
                        pickTmdbSeasonAndApply(
                                a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, activeSeasonFilter[0]);
                    } else {
                        applyCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1);
                    }
                });
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                rLp.bottomMargin = a.dp(8);
                listContainer.addView(row, rLp);
            }
        };

        final int[] searchSeq = {0};
        final Runnable executeSearch = () -> {
            String q = input.getText().toString().trim();
            if (q.isEmpty()) q = defaultQuery;
            if (q.isEmpty()) return;
            TvSeriesScraper.ParsedScrapeQuery parsedInput = TvSeriesScraper.parseScrapeQuery(q);
            if (parsedInput.seasonNumber > 0) {
                activeSeasonFilter[0] = parsedInput.seasonNumber;
                refreshSeasonChip.run();
            }
            final String baseQuerySnap =
                    !parsedInput.baseTitle.isEmpty() ? parsedInput.baseTitle : q;
            final int targetSeasonSnap = activeSeasonFilter[0];
            final int mySeq = ++searchSeq[0];
            final int ticket = a.generation;
            final boolean preferAnime = isAnimeHint(site, video);
            String seasonHint = targetSeasonSnap > 0 ? ("（自动匹配第" + targetSeasonSnap + "季）") : "";
            statusTv.setText("正在检索「" + baseQuerySnap + "」" + seasonHint + "…");
            statusTv.setVisibility(android.view.View.VISIBLE);
            listContainer.removeAllViews();
            a.worker.execute(() -> {
                List<MediaCandidate> found =
                        searchAllCandidates(a, baseQuerySnap, preferAnime, targetSeasonSnap);
                a.ui.post(() -> {
                    if (a.isFinishing() || ticket != a.generation || mySeq != searchSeq[0]) return;
                    allCandidates.clear();
                    allCandidates.addAll(found);
                    renderListRef[0].run();
                });
            });
        };
        seasonChipBtn.setOnClickListener(v -> {
            activeSeasonFilter[0] = 0;
            refreshSeasonChip.run();
            executeSearch.run();
        });

        searchBtn.setOnClickListener(v -> executeSearch.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            executeSearch.run();
            return true;
        });

        AppDialog.Builder b = new AppDialog.Builder(a)
                .setTitle("手动刮削")
                .setView(root)
                .setPositiveButton("不使用刮削", (d, w) -> {
                    SeriesScrapeStore.remove(a, siteKey, videoId, rawTitle);
                    a.toast("已恢复片源默认信息");
                    if (onUpdated != null) onUpdated.run();
                })
                .setNeutralButton("集数/排序修正", (d, w) -> {
                    showLegacySeriesToolHub(a, site, video, activeLine, onUpdated);
                })
                .setNegativeButton("关闭", null);
        dlgRef[0] = b.show();
        executeSearch.run();
    }

    private static void showLegacySeriesToolHub(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Runnable onUpdated) {
        if (a == null || video == null) return;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title.trim() : "";

        final SeriesScrapeStore.OverrideRecord existing =
                SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
        final SeriesScrapeStore.OverrideRecord[] recordRef = {
            existing != null ? existing : new SeriesScrapeStore.OverrideRecord()
        };

        final Cms.Line line =
                activeLine != null
                        ? activeLine
                        : (video.lines != null && !video.lines.isEmpty()
                                ? video.lines.get(0)
                                : null);
        final List<Cms.Episode> episodes =
                line != null && line.episodes != null
                        ? line.episodes
                        : Collections.<Cms.Episode>emptyList();
        final TvSeriesScraper.ScrapedLine[] scrapedRef = {
            TvSeriesScraper.scrapeLine(rawTitle, episodes, recordRef[0])
        };

        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final TextView summaryView =
                a.text(
                        buildStatusSummary(rawTitle, episodes, scrapedRef[0], recordRef[0]),
                        13f,
                        0xffd0d6e2);
        summaryView.setLineSpacing(a.dp(3), 1f);
        summaryView.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        body.addView(summaryView, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] dialogHolder = {null};
        final TextView[] titleViews = new TextView[8];
        final TextView[] badgeViews = new TextView[8];
        final LinearLayout[] rowViews = new LinearLayout[8];

        final Runnable refreshRows =
                () -> {
                    SeriesScrapeStore.OverrideRecord rec = recordRef[0];
                    scrapedRef[0] = TvSeriesScraper.scrapeLine(rawTitle, episodes, rec);
                    TvSeriesScraper.ScrapedLine sc = scrapedRef[0];
                    boolean effectiveSort =
                            rec.sortPreferenceExplicit
                                    ? rec.sortByScrapedEpisode
                                    : sc.sourceOrderScrambled;
                    summaryView.setText(buildStatusSummary(rawTitle, episodes, sc, rec));

                    String offsetText =
                            rec.episodeOffset == 0
                                    ? "0（无偏移）"
                                    : ((rec.episodeOffset > 0 ? "+" : "") + rec.episodeOffset);
                    String[] titles = {
                        "🔍 手动刮削剧集（TMDB）",
                        "🔢 集数整体偏移校正",
                        "↕ 按刮削集数智能排序",
                        "🏷 选集标题显示",
                        "🎬 隐藏预告 / 花絮 / SP 特辑",
                        "✏️ 手动校正单集集号",
                        "💬 绑定精准弹幕番剧（解决弹幕错集）",
                        "↺ 清除本剧刮削覆盖（恢复自动识别）"
                    };
                    String[] badges = {
                        rec.metadataSource.isEmpty() ? "去搜索" : "TMDB",
                        offsetText,
                        effectiveSort ? "已开启" : "已关闭",
                        rec.preferRawEpisodeNames ? "原始清理名" : "精简刮削名",
                        rec.hideSpecials ? "已隐藏" : "全部显示",
                        rec.episodeNumberOverrides.isEmpty()
                                ? "未校正"
                                : ("已校正 " + rec.episodeNumberOverrides.size() + " 集"),
                        rec.danmuAnimeId.isEmpty() ? "未绑定" : "已绑定",
                        "重置"
                    };
                    boolean[] positiveBadges = {
                        !rec.metadataSource.isEmpty(),
                        rec.episodeOffset != 0,
                        effectiveSort,
                        rec.preferRawEpisodeNames,
                        rec.hideSpecials,
                        !rec.episodeNumberOverrides.isEmpty(),
                        !rec.danmuAnimeId.isEmpty(),
                        false
                    };
                    for (int i = 0; i < 8; i++) {
                        if (titleViews[i] != null) titleViews[i].setText(titles[i]);
                        if (badgeViews[i] != null) badgeViews[i].setText(badges[i]);
                        if (rowViews[i] != null) {
                            styleScrapeRow(
                                    a,
                                    rowViews[i],
                                    titleViews[i],
                                    badgeViews[i],
                                    rowViews[i].hasFocus(),
                                    positiveBadges[i]);
                        }
                    }
                };

        for (int i = 0; i < 8; i++) {
            final int which = i;
            final LinearLayout row = a.row();
            row.setTag("scrape-opt:" + i);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
            row.setMinimumHeight(a.dp(44));
            row.setFocusable(true);
            row.setFocusableInTouchMode(false);
            row.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(row, false);

            final TextView titleTv = a.text("", 13.5f, MainActivity.WHITE);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

            final TextView badgeTv = a.text("", 12f, 0xffd0d6e2);
            badgeTv.setSingleLine(true);
            badgeTv.setTypeface(null, Typeface.BOLD);
            badgeTv.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = a.dp(10);
            row.addView(badgeTv, blp);

            rowViews[i] = row;
            titleViews[i] = titleTv;
            badgeViews[i] = badgeTv;

            row.setOnFocusChangeListener((v, f) -> refreshRows.run());
            row.setOnClickListener(
                    v -> {
                        SeriesScrapeStore.OverrideRecord rec = recordRef[0];
                        final Runnable onSubUpdated =
                                () -> {
                                    refreshRows.run();
                                    if (onUpdated != null) onUpdated.run();
                                };
                        if (which == 0) {
                            showUnifiedManualScrapeModal(a, site, video, line, onSubUpdated);
                        } else if (which == 1) {
                            showOffsetPicker(a, siteKey, videoId, rawTitle, rec, onSubUpdated);
                        } else if (which == 2) {
                            boolean curSort =
                                    rec.sortPreferenceExplicit
                                            ? rec.sortByScrapedEpisode
                                            : scrapedRef[0].sourceOrderScrambled;
                            rec.sortPreferenceExplicit = true;
                            rec.sortByScrapedEpisode = !curSort;
                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(rec.sortByScrapedEpisode ? "已开启按刮削集数智能排序" : "已切换为片源原始顺序");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 3) {
                            rec.preferRawEpisodeNames = !rec.preferRawEpisodeNames;
                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(
                                    rec.preferRawEpisodeNames
                                            ? "已切换为原始清理名显示（适合复杂综艺/合集）"
                                            : "已恢复自动刮削精简名显示");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 4) {
                            rec.hideSpecials = !rec.hideSpecials;
                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(rec.hideSpecials ? "已隐藏预告与特辑" : "已恢复显示全部条目");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 5) {
                            showEpisodeManualCorrectList(
                                    a, siteKey, videoId, rawTitle, line, rec, onSubUpdated);
                        } else if (which == 6) {
                            showDanmuAnimeBinder(a, siteKey, videoId, rawTitle, rec, onSubUpdated);
                        } else if (which == 7) {
                            SeriesScrapeStore.remove(a, siteKey, videoId, rawTitle);
                            recordRef[0] = new SeriesScrapeStore.OverrideRecord();
                            a.toast("已清除本剧刮削覆盖，恢复自动识别");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        }
                    });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = a.dp(6);
            body.addView(row, rlp);
        }
        refreshRows.run();

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("剧集内刮削与集数校正")
                        .setWide(true)
                        .setView(body)
                        .setNegativeButton("关闭", null)
                        .show();
        dialogHolder[0] = dialog;
    }

    private static String buildStatusSummary(
            String rawTitle,
            List<Cms.Episode> episodes,
            TvSeriesScraper.ScrapedLine scraped,
            SeriesScrapeStore.OverrideRecord record) {
        StringBuilder msg = new StringBuilder();
        msg.append("作品：")
                .append(
                        record.matchedTitle.isEmpty()
                                ? TvSeriesScraper.cleanWorkTitle(rawTitle)
                                : record.matchedTitle);
        if (!record.metadataSource.isEmpty()) {
            msg.append("（已刮削：")
                    .append("bangumi".equals(record.metadataSource) ? "Bangumi" : "豆瓣")
                    .append("）");
        }
        msg.append("\n当前线路：共 ")
                .append(episodes.size())
                .append(" 项（识别正片 ")
                .append(scraped.regularCount)
                .append(scraped.isVarietyLine ? " 期" : " 集");
        if (scraped.specialCount > 0) {
            msg.append("，特辑/预告 ").append(scraped.specialCount).append(" 项");
        }
        msg.append("）");
        if (scraped.isVarietyLine) {
            msg.append(" · 综艺/分期模式");
        }
        if (scraped.sourceOrderScrambled) {
            msg.append(" · 检测到片源乱序");
        }
        if (record.episodeOffset != 0) {
            msg.append("\n集数偏移：")
                    .append(record.episodeOffset > 0 ? "+" : "")
                    .append(record.episodeOffset);
        }
        if (!record.danmuAnimeId.isEmpty()) {
            msg.append("\n已绑定弹幕番剧：")
                    .append(
                            record.danmuTitleOverride.isEmpty()
                                    ? record.danmuAnimeId
                                    : record.danmuTitleOverride);
        }
        return msg.toString();
    }

    private static void styleScrapeRow(
            MainActivity a,
            LinearLayout row,
            TextView titleTv,
            TextView badgeTv,
            boolean focused,
            boolean positive) {
        row.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : 0x18ffffff,
                        a.dp(12),
                        focused ? 0xffffffff : 0x24ffffff,
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        row.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        row.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        if (titleTv != null) {
            titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
            titleTv.setTypeface(null, focused ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (badgeTv != null) {
            if (focused) {
                badgeTv.setBackground(TvV17Surface.rounded(0x1f000000, a.dp(999), 0x33000000, 1));
                badgeTv.setTextColor(MainActivity.DARK);
            } else if (positive) {
                badgeTv.setBackground(TvV17Surface.rounded(0x33FFFFFF, a.dp(999), 0x73FFFFFF, 1));
                badgeTv.setTextColor(0xFFE8ECF2);
            } else {
                badgeTv.setBackground(TvV17Surface.rounded(0x1effffff, a.dp(999), 0x26ffffff, 1));
                badgeTv.setTextColor(0xffd0d6e2);
            }
        }
    }

    private static void showOffsetPicker(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        String[] labels = new String[OFFSET_PRESETS.length];
        int checked = 5;
        for (int i = 0; i < OFFSET_PRESETS.length; i++) {
            int v = OFFSET_PRESETS[i];
            if (v == record.episodeOffset) checked = i;
            if (v == 0) {
                labels[i] = "0（不偏移 / 默认）";
            } else if (v > 0) {
                labels[i] = "+" + v + " 集（例如源第1集实际为第" + (1 + v) + "集）";
            } else {
                labels[i] = v + " 集（例如源多出 " + (-v) + " 个前导项）";
            }
        }
        new AppDialog.Builder(a)
                .setTitle("集数整体偏移校正")
                .setMessage("当多季连播或片源缺少前导集导致整体错位时，可统一修正显示集号与弹幕匹配集号。")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (d, idx) -> {
                            record.episodeOffset = OFFSET_PRESETS[idx];
                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                            a.toast(
                                    record.episodeOffset == 0
                                            ? "已恢复集数偏移为 0"
                                            : "已设置集数偏移："
                                                    + (record.episodeOffset > 0 ? "+" : "")
                                                    + record.episodeOffset);
                            if (onUpdated != null) onUpdated.run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void showEpisodeManualCorrectList(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Line line,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            a.toast("当前线路没有可校正的剧集");
            return;
        }
        final TvSeriesScraper.ScrapedLine scraped =
                TvSeriesScraper.scrapeLine(rawTitle, line.episodes, record);
        final int count = Math.min(scraped.episodes.size(), 200);
        String[] labels = new String[count];
        for (int i = 0; i < count; i++) {
            TvSeriesScraper.ScrapedEpisode ep = scraped.episodes.get(i);
            String recognized =
                    ep.isSpecial
                            ? ("特辑：" + ep.specialLabel)
                            : (ep.episodeNumber > 0
                                    ? ep.cleanDisplayLabel + (ep.manualOverride ? "（已手动指定）" : "")
                                    : "未识别集号");
            labels[i] = (i + 1) + ". " + ep.rawName + "  →  " + recognized;
        }
        new AppDialog.Builder(a)
                .setTitle("选择要校正集号的条目")
                .setWide(true)
                .setItems(
                        labels,
                        (d, idx) ->
                                showSingleEpisodeNumberInput(
                                        a,
                                        siteKey,
                                        videoId,
                                        rawTitle,
                                        line,
                                        idx,
                                        scraped.episodes.get(idx),
                                        record,
                                        onUpdated))
                .setNegativeButton("返回", null)
                .show();
    }

    private static void showSingleEpisodeNumberInput(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Line line,
            final int sourceIndex,
            final TvSeriesScraper.ScrapedEpisode current,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        final EditText input = new EditText(a);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入真实集号（如 5，留空则恢复自动识别）");
        if (current != null && current.episodeNumber > 0) {
            input.setText(String.valueOf(current.episodeNumber));
            input.setSelection(input.getText().length());
        }
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "单集真实集号"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("校正单集集号")
                .setMessage("原始条目：" + (current != null ? current.rawName : ""))
                .setView(box)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            String val = input.getText().toString().trim();
                            if (val.isEmpty()) {
                                record.episodeNumberOverrides.remove(sourceIndex);
                                a.toast("已清除该集手动覆盖");
                            } else {
                                int num = TvSeriesScraper.parsePositiveInt(val);
                                if (num <= 0 || num > 5000) {
                                    a.toast("请输入 1–5000 之间的有效集号");
                                    return;
                                }
                                record.episodeNumberOverrides.put(sourceIndex, num);
                                a.toast("已将该集校正为第 " + num + " 集");
                            }
                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                            if (onUpdated != null) onUpdated.run();
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    private static void showMetadataSearchPrompt(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line line,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        final String defaultQuery =
                !record.matchedTitle.isEmpty()
                        ? record.matchedTitle
                        : TvSeriesScraper.cleanWorkTitle(video.title);
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入剧名关键词（支持豆瓣与 Bangumi 联合刮削）");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "剧集刮削关键词"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("搜索并刮削剧集元数据")
                .setMessage("将同时检索豆瓣与 Bangumi，获取正确剧名、海报、评分及官方分集标题。")
                .setView(box)
                .setPositiveButton(
                        "开始刮削",
                        (d, w) -> {
                            String q = input.getText().toString().trim();
                            if (q.isEmpty()) q = defaultQuery;
                            runMetadataSearch(a, site, video, q, record, onUpdated);
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    private static void runMetadataSearch(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final String query,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        a.toast("正在刮削「" + query + "」…");
        final int ticket = a.generation;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title.trim() : "";

        final boolean preferAnime = isAnimeHint(site, video);
        a.worker.execute(
                () -> {
                    final List<MediaCandidate> candidates =
                            searchAllCandidates(a, query, preferAnime);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                if (candidates.isEmpty()) {
                                    a.toast("未检索到匹配作品，可缩短剧名关键词重试");
                                    return;
                                }
                                showVisualCandidatePicker(
                                        a,
                                        siteKey,
                                        videoId,
                                        rawTitle,
                                        video,
                                        candidates,
                                        record,
                                        onUpdated);
                            });
                });
    }

    private static final class TmdbSeasonInfo {
        final int seasonNumber;
        final String name;
        final int episodeCount;
        final String airYear;
        final String posterUrl;
        final String overview;

        TmdbSeasonInfo(
                int seasonNumber,
                String name,
                int episodeCount,
                String airYear,
                String posterUrl,
                String overview) {
            this.seasonNumber = seasonNumber;
            this.name = name == null ? "" : name;
            this.episodeCount = episodeCount;
            this.airYear = airYear == null ? "" : airYear;
            this.posterUrl = posterUrl == null ? "" : posterUrl;
            this.overview = overview == null ? "" : overview;
        }
    }

    private static void pickTmdbSeasonAndApply(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        pickTmdbSeasonAndApply(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, 0);
    }

    private static void pickTmdbSeasonAndApply(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated,
            final int preferredSeason) {
        a.toast(
                preferredSeason > 0
                        ? ("正在定位「" + cand.title + "」第 " + preferredSeason + " 季…")
                        : ("正在获取「" + cand.title + "」季数列表…"));
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    final List<TmdbSeasonInfo> seasons = fetchTmdbSeasons(a, cand.subjectId);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                if (seasons.isEmpty()) {
                                    applyCandidateAsync(
                                            a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1);
                                    return;
                                }
                                // Auto-apply matched season directly without forcing a second modal!
                                if (preferredSeason > 0) {
                                    for (TmdbSeasonInfo s : seasons) {
                                        if (s.seasonNumber == preferredSeason) {
                                            MediaCandidate seasonCand =
                                                    new MediaCandidate(
                                                            cand.source,
                                                            cand.subjectId,
                                                            cand.kind,
                                                            cand.title,
                                                            s.airYear.isEmpty() ? cand.year : s.airYear,
                                                            cand.score,
                                                            s.episodeCount > 0 ? s.episodeCount : cand.totalEpisodes,
                                                            s.posterUrl.isEmpty() ? cand.posterUrl : s.posterUrl,
                                                            s.overview.isEmpty() ? cand.synopsis : s.overview);
                                            applyCandidateAsync(
                                                    a,
                                                    siteKey,
                                                    videoId,
                                                    rawTitle,
                                                    video,
                                                    seasonCand,
                                                    record,
                                                    onUpdated,
                                                    s.seasonNumber);
                                            return;
                                        }
                                    }
                                }
                                if (seasons.size() == 1) {
                                    applyCandidateAsync(
                                            a,
                                            siteKey,
                                            videoId,
                                            rawTitle,
                                            video,
                                            cand,
                                            record,
                                            onUpdated,
                                            seasons.get(0).seasonNumber);
                                    return;
                                }
                                int sourceEps = 0;
                                if (video != null && video.lines != null) {
                                    for (Cms.Line ln : video.lines) {
                                        if (ln != null && ln.episodes != null && ln.episodes.size() > sourceEps) {
                                            sourceEps = ln.episodes.size();
                                        }
                                    }
                                }
                                final int srcEpSnap = sourceEps;
                                final boolean offerFullSeries = seasons.size() >= 2;
                                int offsetIdx = offerFullSeries ? 1 : 0;
                                String[] labels = new String[seasons.size() + offsetIdx];
                                if (offerFullSeries) {
                                    labels[0] = "整部合集（自动跨季映射全部分集名称）";
                                }
                                for (int i = 0; i < seasons.size(); i++) {
                                    TmdbSeasonInfo s = seasons.get(i);
                                    StringBuilder sb = new StringBuilder();
                                    if (!s.name.isEmpty()) {
                                        sb.append(s.name);
                                    } else if (s.seasonNumber == 0) {
                                        sb.append("特别篇");
                                    } else {
                                        sb.append("第 ").append(s.seasonNumber).append(" 季");
                                    }
                                    if (s.episodeCount > 0) sb.append(" · ").append(s.episodeCount).append("集");
                                    if (!s.airYear.isEmpty()) sb.append(" · ").append(s.airYear);
                                    labels[i + offsetIdx] = sb.toString();
                                }
                                new AppDialog.Builder(a)
                                        .setTitle("选择季数 · " + cand.title)
                                        .setItems(
                                                labels,
                                                (d, which) -> {
                                                    if (offerFullSeries && which == 0) {
                                                        record.episodeOffset = 0;
                                                        applyCandidateAsync(
                                                                a,
                                                                siteKey,
                                                                videoId,
                                                                rawTitle,
                                                                video,
                                                                cand,
                                                                record,
                                                                onUpdated,
                                                                -1);
                                                        return;
                                                    }
                                                    int sIdx = which - offsetIdx;
                                                    if (sIdx >= 0 && sIdx < seasons.size()) {
                                                        final TmdbSeasonInfo picked = seasons.get(sIdx);
                                                        final MediaCandidate seasonCand =
                                                                new MediaCandidate(
                                                                        cand.source,
                                                                        cand.subjectId,
                                                                        cand.kind,
                                                                        cand.title,
                                                                        picked.airYear.isEmpty()
                                                                                ? cand.year
                                                                                : picked.airYear,
                                                                        cand.score,
                                                                        picked.episodeCount > 0
                                                                                ? picked.episodeCount
                                                                                : cand.totalEpisodes,
                                                                        picked.posterUrl.isEmpty()
                                                                                ? cand.posterUrl
                                                                                : picked.posterUrl,
                                                                        picked.overview.isEmpty()
                                                                                ? cand.synopsis
                                                                                : picked.overview);
                                                        if (picked.seasonNumber > 0
                                                                && srcEpSnap >= 6
                                                                && picked.episodeCount >= srcEpSnap + 6) {
                                                            final int secondOffset =
                                                                    Math.max(1, picked.episodeCount - srcEpSnap);
                                                            String[] splitOpts = {
                                                                    "前半段（第 1–" + srcEpSnap + " 集）",
                                                                    "后半段（第 "
                                                                            + (secondOffset + 1)
                                                                            + "–"
                                                                            + picked.episodeCount
                                                                            + " 集 · 自动偏移 +"
                                                                            + secondOffset
                                                                            + "）",
                                                                    "整季（不拆分 · 共 " + picked.episodeCount + " 集）"
                                                            };
                                                            new AppDialog.Builder(a)
                                                                    .setTitle("TMDB 合并季分段 · " + cand.title)
                                                                    .setItems(
                                                                            splitOpts,
                                                                            (d2, splitIdx) -> {
                                                                                record.episodeOffset =
                                                                                        splitIdx == 1 ? secondOffset : 0;
                                                                                applyCandidateAsync(
                                                                                        a,
                                                                                        siteKey,
                                                                                        videoId,
                                                                                        rawTitle,
                                                                                        video,
                                                                                        seasonCand,
                                                                                        record,
                                                                                        onUpdated,
                                                                                        picked.seasonNumber);
                                                                            })
                                                                    .setNegativeButton("取消", null)
                                                                    .show();
                                                            return;
                                                        }
                                                        applyCandidateAsync(
                                                                a,
                                                                siteKey,
                                                                videoId,
                                                                rawTitle,
                                                                video,
                                                                seasonCand,
                                                                record,
                                                                onUpdated,
                                                                picked.seasonNumber);
                                                    }
                                                })
                                        .setNegativeButton("取消", null)
                                        .show();
                            });
                });
    }

    private static List<TmdbSeasonInfo> fetchTmdbSeasons(MainActivity a, String tmdbId) {
        List<TmdbSeasonInfo> out = new ArrayList<>();
        List<TmdbSeasonInfo> specials = new ArrayList<>();
        try {
            String key = TvTmdbArtworkClient.getApiKey(a);
            if (key == null || key.isEmpty() || tmdbId == null || tmdbId.isEmpty()) return out;
            String apiBase = TvTmdbArtworkClient.getApiBaseUrl(a);
            String imgBase = TvTmdbArtworkClient.getImageBaseUrl(a);
            if (apiBase == null || apiBase.isEmpty()) apiBase = "https://api.themoviedb.org";
            if (imgBase == null || imgBase.isEmpty()) imgBase = "https://image.tmdb.org";
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length() - 1);
            while (imgBase.endsWith("/")) imgBase = imgBase.substring(0, imgBase.length() - 1);
            String pathPrefix = apiBase.endsWith("/3") ? "" : "/3";
            String imgPrefix = imgBase.endsWith("/t/p") ? imgBase : (imgBase + "/t/p");
            boolean bearer = TvTmdbArtworkClient.isBearerToken(key);
            String url =
                    apiBase
                            + pathPrefix
                            + "/tv/"
                            + tmdbId
                            + "?language=zh-CN"
                            + (bearer ? "" : ("&api_key=" + java.net.URLEncoder.encode(key, "UTF-8")));
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0");
            if (bearer) rb.header("Authorization", "Bearer " + key);
            String body = null;
            try (Response resp = TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) body = resp.body().string();
            }
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONArray seasons = root.optJSONArray("seasons");
            if (seasons == null) return out;
            for (int i = 0; i < seasons.length(); i++) {
                JSONObject s = seasons.optJSONObject(i);
                if (s == null) continue;
                int sNum = s.optInt("season_number", -1);
                if (sNum < 0) continue;
                int epCnt = s.optInt("episode_count", 0);
                String name = s.optString("name", "").trim();
                String air = s.optString("air_date", "").trim();
                String airYear = air.length() >= 4 ? air.substring(0, 4) : "";
                String posterPath = s.optString("poster_path", "").trim();
                String poster = posterPath.startsWith("/") ? (imgPrefix + "/w342" + posterPath) : "";
                String overview = s.optString("overview", "").trim();
                TmdbSeasonInfo info = new TmdbSeasonInfo(sNum, name, epCnt, airYear, poster, overview);
                if (sNum == 0) {
                    if (epCnt > 0) specials.add(info);
                } else {
                    out.add(info);
                }
            }
            out.addAll(specials);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Map<Integer, String> fetchTmdbSeasonEpisodeTitles(
            MainActivity a, String tmdbId, int seasonNumber) {
        Map<Integer, String> out = new LinkedHashMap<>();
        try {
            String key = TvTmdbArtworkClient.getApiKey(a);
            if (key == null || key.isEmpty() || tmdbId == null || tmdbId.isEmpty() || seasonNumber < 0) {
                return out;
            }
            String apiBase = TvTmdbArtworkClient.getApiBaseUrl(a);
            if (apiBase == null || apiBase.isEmpty()) apiBase = "https://api.themoviedb.org";
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length() - 1);
            String pathPrefix = apiBase.endsWith("/3") ? "" : "/3";
            boolean bearer = TvTmdbArtworkClient.isBearerToken(key);
            String url =
                    apiBase
                            + pathPrefix
                            + "/tv/"
                            + tmdbId
                            + "/season/"
                            + seasonNumber
                            + "?language=zh-CN"
                            + (bearer ? "" : ("&api_key=" + java.net.URLEncoder.encode(key, "UTF-8")));
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0");
            if (bearer) rb.header("Authorization", "Bearer " + key);
            String body = null;
            try (Response resp = TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) body = resp.body().string();
            }
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONArray eps = root.optJSONArray("episodes");
            if (eps == null) return out;
            for (int i = 0; i < eps.length(); i++) {
                JSONObject ep = eps.optJSONObject(i);
                if (ep == null) continue;
                int num = ep.optInt("episode_number", i + 1);
                String name = ep.optString("name", "").trim();
                if (num > 0 && !name.isEmpty()) {
                    out.put(num, name);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void applyCandidateAsync(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        applyCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1);
    }

    private static void applyCandidateAsync(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated,
            final int tmdbSeasonNumber) {
        String seasonSuffix = tmdbSeasonNumber > 0 ? (" 第" + tmdbSeasonNumber + "季") : "";
        a.toast("正在同步「" + cand.title + seasonSuffix + "」分集信息…");
        a.worker.execute(
                () -> {
                    Map<Integer, String> epTitles = new LinkedHashMap<>();
                    String poster = cand.posterUrl;
                    String synopsis = cand.synopsis;
                    double score = cand.score;
                    int totalEps = cand.totalEpisodes;
                    String year = cand.year;

                    if ("tmdb".equals(cand.source) && tmdbSeasonNumber >= 0) {
                        epTitles = fetchTmdbSeasonEpisodeTitles(a, cand.subjectId, tmdbSeasonNumber);
                        if (!epTitles.isEmpty() && totalEps <= 0) {
                            totalEps = epTitles.size();
                        }
                    } else if ("bangumi".equals(cand.source)) {
                        epTitles = fetchBangumiEpisodeTitles(cand.subjectId);
                    } else if ("douban".equals(cand.source)) {
                        JSONObject detail = fetchDoubanDetail(cand.kind, cand.subjectId);
                        if (detail != null) {
                            String intro = detail.optString("intro", "").trim();
                            if (!intro.isEmpty()) synopsis = intro;
                            JSONObject pic = detail.optJSONObject("pic");
                            if (pic != null) {
                                String large = pic.optString("large", "").trim();
                                if (!large.isEmpty()) poster = large;
                            }
                            JSONObject rating = detail.optJSONObject("rating");
                            if (rating != null && rating.optDouble("value", 0) > 0) {
                                score = rating.optDouble("value", score);
                            }
                            int epCnt = detail.optInt("episodes_count", 0);
                            if (epCnt > 0) totalEps = epCnt;
                            String y = detail.optString("year", "").trim();
                            if (!y.isEmpty()) year = y;
                        }
                    }

                    boolean sameWork =
                            cand.subjectId.equals(record.subjectId)
                                    && cand.source.equals(record.metadataSource);
                    record.matchedTitle = cand.title;
                    record.metadataSource = cand.source;
                    record.subjectId = cand.subjectId;
                    record.posterUrl = poster;
                    record.synopsis = synopsis;
                    record.year = year;
                    record.doubanScore = score;
                    record.totalEpisodes = totalEps;
                    record.danmuTitleOverride = cand.title;
                    if (!epTitles.isEmpty()) {
                        record.officialEpisodeTitles.clear();
                        record.officialEpisodeTitles.putAll(epTitles);
                    }
                    String backdropUrl = sameWork ? record.backdropUrl : "";
                    String logoUrl = "";
                    if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                        TvSeriesScraper.ParsedScrapeQuery artParsed =
                                TvSeriesScraper.parseScrapeQuery(rawTitle);
                        int artTargetSeason = artParsed.seasonNumber;
                        TvTmdbArtworkClient.ArtworkResult tmdb = null;
                        if ("tmdb".equalsIgnoreCase(cand.source)
                                && cand.subjectId != null
                                && !cand.subjectId.trim().isEmpty()) {
                            tmdb =
                                    TvTmdbArtworkClient.resolveArtworkById(
                                            a,
                                            "movie".equals(cand.kind) ? "movie" : "tv",
                                            cand.subjectId,
                                            cand.title,
                                            artTargetSeason);
                        }
                        if (tmdb == null) {
                            TvSeriesScraper.ParsedScrapeQuery candParsed =
                                    TvSeriesScraper.parseScrapeQuery(cand.title);
                            String artQueryTitle =
                                    !candParsed.baseTitle.isEmpty()
                                            ? candParsed.baseTitle
                                            : cand.title;
                            tmdb =
                                    TvTmdbArtworkClient.resolveArtwork(
                                            a, artQueryTitle, year, !"movie".equals(cand.kind));
                        }
                        if (tmdb != null) {
                            if (tmdb.hasBackdrop()) backdropUrl = tmdb.backdropUrl;
                            else if (!tmdb.seasonPosterUrl.isEmpty()) backdropUrl = tmdb.seasonPosterUrl;
                            if (tmdb.hasLogo()) logoUrl = tmdb.logoUrl;
                        }
                    }
                    if (logoUrl.isEmpty()) {
                        String galleryUrl =
                                TvClearLogoResolver.findPreferredGalleryLogo(
                                        cand.title, year, !"movie".equals(cand.kind));
                        if (galleryUrl != null && !galleryUrl.isEmpty()) logoUrl = galleryUrl;
                        else if (sameWork) logoUrl = record.logoUrl;
                    }
                    record.backdropUrl = backdropUrl == null ? "" : backdropUrl;
                    record.logoUrl = logoUrl;
                    TvMdbListClient.invalidateCache();
                    ImmersivePoster.invalidateCachedBackdrop(a, rawTitle, video != null ? video.year : "");
                    ImmersivePoster.invalidateCachedBackdrop(a, cand.title, year);
                    SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                    if (!record.backdropUrl.isEmpty() || !record.logoUrl.isEmpty()) {
                        SeriesScrapeStore.saveArtworkOverride(
                                a,
                                siteKey,
                                videoId,
                                cand.title,
                                record.backdropUrl,
                                record.logoUrl);
                    }

                    final int hydratedCount = epTitles.size();
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()) return;
                                applyOverrideToVideo(video, record);
                                String msg = "已绑定「" + cand.title + "」";
                                if (hydratedCount > 0) {
                                    msg += " · 已同步 " + hydratedCount + " 集官方标题";
                                }
                                a.toast(msg);
                                if (onUpdated != null) onUpdated.run();
                            });
                });
    }

    static void applyOverrideToVideo(Cms.Video video, SeriesScrapeStore.OverrideRecord record) {
        if (video == null || record == null) return;
        if (!record.posterUrl.isEmpty()) video.poster = record.posterUrl;
        if (!record.synopsis.isEmpty()) video.description = record.synopsis;
        if (!record.year.isEmpty()) video.year = record.year;
        if (record.doubanScore > 0.1) {
            video.doubanScore = String.format(Locale.US, "%.1f", record.doubanScore);
        }
    }

    private static void showDanmuAnimeBinder(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        DanmuSettingsPanel.DanmuConfig cfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice());
        final DandanplayProvider provider = cfg.createProvider();
        if (provider.getConfiguredOrigins().isEmpty()) {
            a.toast("尚未配置弹幕服务源，请先在播放器的「弹幕设置」中填写弹幕服务器地址");
            return;
        }
        final String defaultQuery =
                !record.danmuTitleOverride.isEmpty()
                        ? record.danmuTitleOverride
                        : (!record.matchedTitle.isEmpty()
                                ? record.matchedTitle
                                : TvSeriesScraper.cleanWorkTitle(rawTitle));
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入番剧 / 剧集名称搜索弹幕库");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "弹幕番剧名称"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("绑定精准弹幕番剧")
                .setMessage("绑定后，本剧所有剧集都将固定从所选番剧按刮削后的真实集号拉取弹幕。")
                .setView(box)
                .setPositiveButton(
                        "搜索弹幕库",
                        (d, w) -> {
                            final String q =
                                    input.getText().toString().trim().isEmpty()
                                            ? defaultQuery
                                            : input.getText().toString().trim();
                            a.toast("正在检索弹幕番剧「" + q + "」…");
                            a.worker.execute(
                                    () -> {
                                        try {
                                            DanmuProvider.CancellationToken token =
                                                    new DanmuProvider.CancellationToken();
                                            List<DanmuProvider.Candidate> found =
                                                    provider.matchOrSearch(
                                                            new DanmuProvider.MatchQuery(
                                                                    q, "", 0, 0L),
                                                            token);
                                            final Map<String, DanmuProvider.Candidate> uniqueAnime =
                                                    new LinkedHashMap<>();
                                            if (found != null) {
                                                for (DanmuProvider.Candidate c : found) {
                                                    if (c == null
                                                            || c.animeId == null
                                                            || c.animeId.isEmpty()) continue;
                                                    String k = c.sourceOrigin + "|" + c.animeId;
                                                    if (!uniqueAnime.containsKey(k)) {
                                                        uniqueAnime.put(k, c);
                                                    }
                                                }
                                            }
                                            final List<DanmuProvider.Candidate> animeList =
                                                    new ArrayList<>(uniqueAnime.values());
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing()) return;
                                                        if (animeList.isEmpty()) {
                                                            a.toast("弹幕库未找到匹配番剧，请更换关键词");
                                                            return;
                                                        }
                                                        String[] opts =
                                                                new String[animeList.size()];
                                                        for (int i = 0; i < animeList.size(); i++) {
                                                            DanmuProvider.Candidate c =
                                                                    animeList.get(i);
                                                            opts[i] =
                                                                    c.animeTitle
                                                                            + "  (ID: "
                                                                            + c.animeId
                                                                            + ")";
                                                        }
                                                        new AppDialog.Builder(a)
                                                                .setTitle("选择要绑定的弹幕番剧")
                                                                .setWide(true)
                                                                .setItems(
                                                                        opts,
                                                                        (dlg, idx) -> {
                                                                            DanmuProvider.Candidate
                                                                                    picked =
                                                                                            animeList
                                                                                                    .get(
                                                                                                            idx);
                                                                            record.danmuAnimeId =
                                                                                    picked.animeId;
                                                                            record.danmuTitleOverride =
                                                                                    picked.animeTitle;
                                                                            record.danmuOrigin =
                                                                                    picked.sourceOrigin;
                                                                            TvMdbListClient.invalidateCache(); SeriesScrapeStore.save(
                                                                                    a, siteKey,
                                                                                    videoId,
                                                                                    rawTitle,
                                                                                    record);
                                                                            a.toast(
                                                                                    "已绑定弹幕番剧："
                                                                                            + picked.animeTitle);
                                                                            if (onUpdated != null)
                                                                                onUpdated.run();
                                                                        })
                                                                .setNegativeButton("取消", null)
                                                                .show();
                                                    });
                                        } catch (Exception e) {
                                            AppLog.w(
                                                    "TvSeriesScrapeDialog",
                                                    "Danmu search failed",
                                                    e);
                                            a.ui.post(() -> a.toast("弹幕番剧搜索失败，请检查弹幕服务地址"));
                                        }
                                    });
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    static boolean isAnimeHint(Cms.Site site, Cms.Video video) {
        StringBuilder sb = new StringBuilder();
        if (site != null && site.name != null) sb.append(site.name).append(' ');
        if (video != null) {
            if (video.genre != null) sb.append(video.genre).append(' ');
            if (video.tag != null) sb.append(video.tag).append(' ');
            if (video.remarks != null) sb.append(video.remarks).append(' ');
            if (video.title != null) sb.append(video.title);
        }
        String text = sb.toString().toLowerCase(java.util.Locale.ROOT);
        return text.contains("动漫")
                || text.contains("番剧")
                || text.contains("动画")
                || text.contains("日漫")
                || text.contains("国漫")
                || text.contains("anime")
                || text.contains("bangumi")
                || text.contains("ova");
    }

    private static void showVisualCandidatePicker(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final List<MediaCandidate> candidates,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout list = a.vertical();
        list.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        scroll.addView(list);

        final AppDialog[] dlgRef = new AppDialog[1];
        for (int i = 0; i < candidates.size(); i++) {
            final MediaCandidate cand = candidates.get(i);
            LinearLayout row = a.row();
            row.setFocusable(true);
            row.setClickable(true);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            int pad = a.dp(10);
            row.setPadding(pad, a.dp(8), pad, a.dp(8));
            android.graphics.drawable.GradientDrawable cardBg =
                    new android.graphics.drawable.GradientDrawable();
            cardBg.setColor(0x18ffffff);
            cardBg.setCornerRadius(a.dp(10));
            cardBg.setStroke(a.dp(1), 0x26ffffff);
            row.setBackground(cardBg);
            row.setOnFocusChangeListener(
                    (v, hasFocus) -> {
                        cardBg.setColor(hasFocus ? 0x38ffffff : 0x16ffffff);
                        cardBg.setStroke(
                                a.dp(hasFocus ? 2 : 1), hasFocus ? 0xffffffff : 0x26ffffff);
                        v.setScaleX(hasFocus ? 1.015f : 1f);
                        v.setScaleY(hasFocus ? 1.015f : 1f);
                    });

            android.widget.ImageView posterView = new android.widget.ImageView(a);
            posterView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            android.graphics.drawable.GradientDrawable posterBg =
                    new android.graphics.drawable.GradientDrawable();
            posterBg.setColor(0xff181c26);
            posterBg.setCornerRadius(a.dp(6));
            posterView.setBackground(posterBg);
            posterView.setClipToOutline(true);
            LinearLayout.LayoutParams pLp =
                    new LinearLayout.LayoutParams(a.dp(54), a.dp(76));
            pLp.rightMargin = a.dp(14);
            row.addView(posterView, pLp);
            if (cand.posterUrl != null && !cand.posterUrl.isEmpty()) {
                ImageLoader.loadPosterBitmap(
                        a,
                        cand.posterUrl,
                        a.dp(54),
                        a.dp(76),
                        a.generation,
                        bmp -> {
                            if (bmp != null && !bmp.isRecycled()) {
                                posterView.setImageBitmap(bmp);
                            }
                        });
            }

            LinearLayout infoCol = a.vertical();
            TextView titleTv = a.text(cand.title, 15.5f, 0xffffffff);
            titleTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            String srcLabel =
                    "tmdb".equals(cand.source)
                            ? "TMDB"
                            : ("bangumi".equals(cand.source) ? "Bangumi 番剧" : "豆瓣");
            String kindLabel =
                    "movie".equals(cand.kind)
                            ? "电影"
                            : ("anime".equals(cand.kind) ? "动漫" : "剧集");
            StringBuilder meta = new StringBuilder(srcLabel).append(" · ").append(kindLabel);
            if (!cand.year.isEmpty()) meta.append(" · ").append(cand.year);
            if (cand.totalEpisodes > 0) meta.append(" · ").append(cand.totalEpisodes).append("集");
            if (cand.score > 0) {
                meta.append(" · ★ ").append(String.format(java.util.Locale.US, "%.1f", cand.score));
            }
            TextView metaTv = a.text(meta.toString(), 12.5f, 0xff9fb0c8);
            metaTv.setPadding(0, a.dp(4), 0, 0);
            infoCol.addView(metaTv);

            if (cand.synopsis != null && !cand.synopsis.isEmpty()) {
                TextView synTv = a.text(cand.synopsis, 11.5f, 0x99cbd5e1);
                synTv.setMaxLines(2);
                synTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                synTv.setPadding(0, a.dp(3), 0, 0);
                infoCol.addView(synTv);
            }
            row.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1f));

            row.setOnClickListener(
                    v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        applyCandidateAsync(
                                a,
                                siteKey,
                                videoId,
                                rawTitle,
                                video,
                                cand,
                                record,
                                onUpdated);
                    });

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            rLp.bottomMargin = a.dp(8);
            list.addView(row, rLp);
        }

        dlgRef[0] =
                new AppDialog.Builder(a)
                        .setTitle("选择正确匹配作品（" + candidates.size() + "，可看海报区分同名动漫/剧集）")
                        .setWide(true)
                        .setView(scroll)
                        .setNegativeButton("取消", null)
                        .create();
        dlgRef[0].show();
    }

    static List<MediaCandidate> searchDoubanAndBangumi(String query) {
        return searchAllCandidates(MainActivity.activeActivity, query, false);
    }

    static List<MediaCandidate> searchAllCandidates(
            MainActivity a, String query, boolean preferAnime) {
        return searchAllCandidates(a, query, preferAnime, 0);
    }

    static List<MediaCandidate> searchAllCandidates(
            MainActivity a, String query, boolean preferAnime, int explicitTargetSeason) {
        List<MediaCandidate> merged = new ArrayList<>();
        if (a == null || !TvTmdbArtworkClient.hasValidApiKey(a)) return merged;
        TvSeriesScraper.ParsedScrapeQuery parsed = TvSeriesScraper.parseScrapeQuery(query);
        final String baseTitle =
                !parsed.baseTitle.isEmpty() ? parsed.baseTitle : TvSeriesScraper.cleanWorkTitle(query);
        if (baseTitle.isEmpty()) return merged;
        final int targetSeason =
                explicitTargetSeason > 0 ? explicitTargetSeason : parsed.seasonNumber;
        java.util.Set<String> seenKeys = new java.util.HashSet<>();
        List<MediaCandidate> primary = searchTmdb(a, baseTitle);
        for (MediaCandidate c : primary) {
            if (seenKeys.add(c.source + ":" + c.subjectId)) merged.add(c);
        }
        if (merged.isEmpty()) {
            String shortPrefix = TvTmdbArtworkClient.extractAnimeShortPrefix(baseTitle);
            if (!shortPrefix.isEmpty() && !shortPrefix.equals(baseTitle)) {
                List<MediaCandidate> fallback = searchTmdb(a, shortPrefix);
                for (MediaCandidate c : fallback) {
                    if (seenKeys.add(c.source + ":" + c.subjectId)) merged.add(c);
                }
            }
        }
        final String targetYear = !parsed.year.isEmpty() ? parsed.year : extractOptionalYear(query);
        if (merged.size() > 1) {
            java.util.Collections.sort(
                    merged,
                    (c1, c2) -> {
                        int sa =
                                scoreCandidateWithSeason(
                                        baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c1);
                        int sb =
                                scoreCandidateWithSeason(
                                        baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c2);
                        return Integer.compare(sb, sa);
                    });
        }
        return merged;
    }

    private static int scoreCandidateWithSeason(
            String scoringQuery,
            String baseTitle,
            int targetSeason,
            String targetYear,
            boolean preferAnime,
            MediaCandidate c) {
        int s =
                TvSeriesScraper.scoreMetadataCandidate(
                        "tmdb".equals(c.source) ? baseTitle : scoringQuery,
                        targetYear,
                        true,
                        0,
                        c.title,
                        c.year,
                        c.kind,
                        c.totalEpisodes,
                        c.posterUrl,
                        c.score);
        if (targetSeason >= 2) {
            if ("douban".equals(c.source)
                    && TvSeriesScraper.isSameWorkSeasonMatch(baseTitle, targetSeason, c.title)) {
                // Direct season entry on Douban (e.g. "庆余年 第二季") wins top slot for 1-click apply
                s += 45;
            } else if ("tmdb".equals(c.source)
                    && !"movie".equals(c.kind)
                    && TvSeriesScraper.normalizeCoreKey(baseTitle)
                            .equals(TvSeriesScraper.normalizeCoreKey(c.title))) {
                // TMDB parent series (auto-jumps to targetSeason on click) stays right at the top
                s += 30;
            }
        }
        if (preferAnime) {
            if ("bangumi".equals(c.source) || "anime".equals(c.kind)) s += 35;
        }
        if ("tmdb".equals(c.source) && !c.posterUrl.isEmpty()) s += 8;
        if ("douban".equals(c.source) && c.score >= 2.0) s += 8;
        return s;
    }

    private static List<MediaCandidate> searchTmdb(MainActivity a, String query) {
        List<MediaCandidate> out = new ArrayList<>();
        try {
            String key = TvTmdbArtworkClient.getApiKey(a);
            if (key == null || key.isEmpty()) return out;
            String apiBase = TvTmdbArtworkClient.getApiBaseUrl(a);
            String imgBase = TvTmdbArtworkClient.getImageBaseUrl(a);
            if (apiBase == null || apiBase.isEmpty()) apiBase = "https://api.themoviedb.org";
            if (imgBase == null || imgBase.isEmpty()) imgBase = "https://image.tmdb.org";
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length() - 1);
            while (imgBase.endsWith("/")) imgBase = imgBase.substring(0, imgBase.length() - 1);
            String pathPrefix = apiBase.endsWith("/3") ? "" : "/3";
            boolean bearer = TvTmdbArtworkClient.isBearerToken(key);
            String url =
                    apiBase
                            + pathPrefix
                            + "/search/multi?language=zh-CN&include_adult=false&query="
                            + java.net.URLEncoder.encode(query, "UTF-8")
                            + (bearer ? "" : ("&api_key=" + java.net.URLEncoder.encode(key, "UTF-8")));
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0");
            if (bearer) rb.header("Authorization", "Bearer " + key);
            String body = null;
            try (Response resp = TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    body = resp.body().string();
                }
            }
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONArray results = root.optJSONArray("results");
            if (results == null) return out;
            int limit = Math.min(results.length(), 8);
            for (int i = 0; i < limit; i++) {
                JSONObject obj = results.optJSONObject(i);
                if (obj == null) continue;
                String mediaType = obj.optString("media_type", "");
                if (!"tv".equals(mediaType) && !"movie".equals(mediaType)) continue;
                String title =
                        "movie".equals(mediaType)
                                ? obj.optString("title", "").trim()
                                : obj.optString("name", "").trim();
                if (title.isEmpty()) continue;
                String dateStr =
                        "movie".equals(mediaType)
                                ? obj.optString("release_date", "")
                                : obj.optString("first_air_date", "");
                String year = dateStr.length() >= 4 ? dateStr.substring(0, 4) : "";
                String posterPath = obj.optString("poster_path", "").trim();
                String imgPrefix = imgBase.endsWith("/t/p") ? imgBase : (imgBase + "/t/p");
                String poster =
                        posterPath.startsWith("/")
                                ? (imgPrefix + "/w342" + posterPath)
                                : "";
                boolean isAnimation = false;
                JSONArray genres = obj.optJSONArray("genre_ids");
                if (genres != null) {
                    for (int g = 0; g < genres.length(); g++) {
                        if (genres.optInt(g) == 16) {
                            isAnimation = true;
                            break;
                        }
                    }
                }
                String kind = "movie".equals(mediaType) ? "movie" : (isAnimation ? "anime" : "tv");
                double score = obj.optDouble("vote_average", 0.0);
                String overview = obj.optString("overview", "").trim();
                String id = String.valueOf(obj.optInt("id"));
                out.add(new MediaCandidate("tmdb", id, kind, title, year, score, 0, poster, overview));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String extractOptionalYear(String raw) {
        if (raw == null) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?<![0-9])(19[4-9]\\d|20[0-3]\\d)(?![0-9])")
                        .matcher(raw);
        String found = "";
        while (m.find()) {
            found = m.group(1);
        }
        return found;
    }

    private static List<MediaCandidate> searchDouban(String query) {
        List<MediaCandidate> out = new ArrayList<>();
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        final String ua =
                "Mozilla/5.0 (Linux; Android 12; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
        final String bidCookie = "bid=KinoTV96ab7";
        // Channel 1: Douban Rexxar search API (returns rating + cover directly)
        try {
            String url =
                    "https://m.douban.com/rexxar/api/v2/search/weixin?q="
                            + URLEncoder.encode(query, StandardCharsets.UTF_8.name())
                            + "&start=0&count=10";
            String body = httpGetWithCookie(url, "https://m.douban.com/search/", ua, bidCookie);
            if (body != null && body.trim().startsWith("{")) {
                JSONObject root = new JSONObject(body);
                JSONObject subjects = root.optJSONObject("subjects");
                JSONArray items =
                        subjects != null ? subjects.optJSONArray("items") : root.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length() && out.size() < 6; i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        JSONObject target = item.optJSONObject("target");
                        if (target == null) target = item;
                        String id = target.optString("id", "").trim();
                        String title = target.optString("title", "").trim();
                        if (id.isEmpty() || title.isEmpty() || !seenIds.add(id)) continue;
                        String type = item.optString("target_type", target.optString("type", "movie"));
                        String kind = "tv".equalsIgnoreCase(type) ? "tv" : "movie";
                        String year = target.optString("year", "").trim();
                        double score = 0.0;
                        JSONObject rating = target.optJSONObject("rating");
                        if (rating != null) score = rating.optDouble("value", 0.0);
                        String poster = target.optString("cover_url", "").trim();
                        out.add(new MediaCandidate("douban", id, kind, title, year, score, 0, poster, ""));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // Channel 2: Douban movie subject_suggest fallback (resilient when Rexxar rate-limits)
        if (out.size() < 4) {
            try {
                String url =
                        "https://movie.douban.com/j/subject_suggest?q="
                                + URLEncoder.encode(query, StandardCharsets.UTF_8.name());
                String body = httpGetWithCookie(url, "https://movie.douban.com/", ua, bidCookie);
                if (body != null && body.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(body);
                    for (int i = 0; i < arr.length() && out.size() < 6; i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String itemUrl = o.optString("url", "");
                        String type = o.optString("type", "");
                        if (itemUrl.contains("/celebrity/")
                                || itemUrl.contains("/personage/")
                                || "celebrity".equalsIgnoreCase(type)) {
                            continue;
                        }
                        String id = o.optString("id", "").trim();
                        String title = o.optString("title", "").trim();
                        if (id.isEmpty() || title.isEmpty() || !seenIds.add(id)) continue;
                        String epStr = o.optString("episode", "").trim();
                        int eps = 0;
                        try {
                            if (!epStr.isEmpty()) eps = Integer.parseInt(epStr);
                        } catch (NumberFormatException ignored) {}
                        boolean isTv = eps > 0 || "tv".equalsIgnoreCase(type)
                                || TvSeriesScraper.parseScrapeQuery(title).seasonNumber > 0;
                        String kind = isTv ? "tv" : "movie";
                        String year = o.optString("year", "").trim();
                        String poster = o.optString("img", "").trim();
                        String sub = o.optString("sub_title", "").trim();
                        out.add(new MediaCandidate("douban", id, kind, title, year, 0.0, eps, poster, sub));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static List<MediaCandidate> searchBangumi(String query) {
        List<MediaCandidate> out = new ArrayList<>();
        final String bgmUa = "Kino/1.0 (https://github.com/Poixtig/Kino)";
        // Primary: Bangumi v0 POST search API with server-side type filter [2=anime, 6=real TV]
        try {
            JSONObject reqObj = new JSONObject();
            reqObj.put("keyword", query);
            JSONObject filterObj = new JSONObject();
            JSONArray types = new JSONArray();
            types.put(2);
            types.put(6);
            filterObj.put("type", types);
            reqObj.put("filter", filterObj);
            okhttp3.RequestBody rb =
                    okhttp3.RequestBody.create(
                            reqObj.toString(),
                            okhttp3.MediaType.parse("application/json; charset=utf-8"));
            Request req =
                    new Request.Builder()
                            .url("https://api.bgm.tv/v0/search/subjects?limit=8")
                            .header("User-Agent", bgmUa)
                            .header("Accept", "application/json")
                            .post(rb)
                            .build();
            try (Response resp = HTTP.newCall(req).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    String body = resp.body().string();
                    if (body != null && body.trim().startsWith("{")) {
                        JSONObject root = new JSONObject(body);
                        JSONArray data = root.optJSONArray("data");
                        if (data != null) {
                            for (int i = 0; i < data.length() && out.size() < 6; i++) {
                                JSONObject item = data.optJSONObject(i);
                                if (item == null) continue;
                                int type = item.optInt("type", 0);
                                if (type != 2 && type != 6) continue;
                                String id = String.valueOf(item.optInt("id", 0));
                                if ("0".equals(id)) continue;
                                String nameCn = item.optString("name_cn", "").trim();
                                String name = nameCn.isEmpty() ? item.optString("name", "").trim() : nameCn;
                                if (name.isEmpty()) continue;
                                String dateStr = item.optString("date", "").trim();
                                String year = dateStr.length() >= 4 ? dateStr.substring(0, 4) : "";
                                double score = item.optDouble("score", 0.0);
                                JSONObject rating = item.optJSONObject("rating");
                                if (score <= 0.1 && rating != null) score = rating.optDouble("score", 0.0);
                                int eps = item.optInt("eps", item.optInt("total_episodes", 0));
                                String poster = item.optString("image", "").trim();
                                JSONObject images = item.optJSONObject("images");
                                if (poster.isEmpty() && images != null) {
                                    poster = images.optString("large", images.optString("common", "")).trim();
                                }
                                String summary = item.optString("summary", "").trim();
                                String platform = item.optString("platform", "").trim();
                                String kind =
                                        (platform.contains("剧场") || "剧场版".equals(platform))
                                                ? "movie"
                                                : (type == 2 ? "anime" : "tv");
                                out.add(new MediaCandidate("bangumi", id, kind, name, year, score, eps, poster, summary));
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!out.isEmpty()) return out;
        // Fallback: legacy GET search with larger max_results so books/music don't crowd out anime
        try {
            String url =
                    "https://api.bgm.tv/search/subject/"
                            + URLEncoder.encode(query, StandardCharsets.UTF_8.name())
                            + "?responseGroup=large&max_results=16";
            String body = httpGet(url, null, bgmUa);
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONArray list = root.optJSONArray("list");
            if (list == null) return out;
            for (int i = 0; i < list.length() && out.size() < 6; i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                int type = item.optInt("type", 0);
                if (type != 2 && type != 6) continue;
                String id = String.valueOf(item.optInt("id", 0));
                if ("0".equals(id)) continue;
                String nameCn = item.optString("name_cn", "").trim();
                String name = nameCn.isEmpty() ? item.optString("name", "").trim() : nameCn;
                if (name.isEmpty()) continue;
                String airDate = item.optString("air_date", "").trim();
                String year = airDate.length() >= 4 ? airDate.substring(0, 4) : "";
                double score = 0.0;
                JSONObject rating = item.optJSONObject("rating");
                if (rating != null) score = rating.optDouble("score", 0.0);
                int eps = item.optInt("eps_count", item.optInt("eps", 0));
                String poster = "";
                JSONObject images = item.optJSONObject("images");
                if (images != null) {
                    poster = images.optString("large", images.optString("common", "")).trim();
                }
                String summary = item.optString("summary", "").trim();
                out.add(
                        new MediaCandidate(
                                "bangumi", id, type == 2 ? "anime" : "tv", name, year, score, eps, poster, summary));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static JSONObject fetchDoubanDetail(String kind, String subjectId) {
        if (subjectId == null || subjectId.isEmpty()) return null;
        try {
            String url = "https://m.douban.com/rexxar/api/v2/" + kind + "/" + subjectId;
            String body =
                    httpGet(
                            url,
                            "https://m.douban.com/",
                            "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
            if (body != null && body.trim().startsWith("{")) {
                return new JSONObject(body);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static Map<Integer, String> fetchBangumiEpisodeTitles(String subjectId) {
        Map<Integer, String> map = new LinkedHashMap<>();
        if (subjectId == null || subjectId.isEmpty()) return map;
        try {
            String url =
                    "https://api.bgm.tv/v0/episodes?subject_id="
                            + URLEncoder.encode(subjectId, StandardCharsets.UTF_8.name())
                            + "&type=0&limit=100";
            String body = httpGet(url, null, "Kino/0.0.1 (AndroidTV)");
            if (body == null || body.isEmpty()) return map;
            JSONObject root = new JSONObject(body);
            JSONArray data = root.optJSONArray("data");
            if (data == null) return map;
            for (int i = 0; i < data.length(); i++) {
                JSONObject ep = data.optJSONObject(i);
                if (ep == null) continue;
                int epNum = (int) Math.round(ep.optDouble("ep", ep.optDouble("sort", 0)));
                if (epNum <= 0) continue;
                String nameCn = ep.optString("name_cn", "").trim();
                String name = nameCn.isEmpty() ? ep.optString("name", "").trim() : nameCn;
                if (!name.isEmpty()) {
                    map.put(epNum, name);
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private static String httpGet(String url, String referer, String ua) throws IOException {
        return httpGetWithCookie(url, referer, ua, null);
    }

    private static String httpGetWithCookie(String url, String referer, String ua, String cookie)
            throws IOException {
        Request.Builder rb =
                new Request.Builder()
                        .url(url)
                        .header("User-Agent", ua)
                        .header("Accept", "application/json, text/plain, */*");
        if (referer != null && !referer.isEmpty()) {
            rb.header("Referer", referer);
        }
        if (cookie != null && !cookie.isEmpty()) {
            rb.header("Cookie", cookie);
        }
        try (Response resp = HTTP.newCall(rb.build()).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return "";
            return resp.body().string();
        }
    }
}
