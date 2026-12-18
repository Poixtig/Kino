// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Interactive TV online subtitle search & picker dialog modeled after {@link TvSeriesScrapeDialog}.
 * Lets the user inspect/edit the search query (via D-pad or mobile QR input), filter results by
 * language (全部/简体/繁体/双语/英文), see duration-match badges, and download/mount in one click.
 */
final class TvOnlineSubtitleDialog {

    interface OnSubtitleMounted {
        void onMounted(KinoOnlineSubtitleClient.Result picked, android.net.Uri localUri, String mime);
    }

    private TvOnlineSubtitleDialog() {}

    static void show(
            final MainActivity a,
            final String initialQuery,
            final String imdbId,
            final int season,
            final int episode,
            final long videoDurationMs,
            final OnSubtitleMounted callback) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final String defaultQuery = initialQuery == null ? "" : initialQuery.trim();
        final LinearLayout root = a.vertical();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(4));

        // 1. Search bar row: [Editable input + QR] + [搜索]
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
        input.setHint("输入中文或英文片名关键词（支持扫码输入）");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x26ffffff, 12));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, -2, 1f);
        inLp.rightMargin = a.dp(10);
        searchRow.addView(TvQrInputHelper.wrap(a, input, "在线字幕关键词"), inLp);

        final Button searchBtn = new Button(a);
        searchBtn.setText("搜索");
        searchBtn.setAllCaps(false);
        searchBtn.setTextSize(13.5f);
        searchBtn.setTextColor(MainActivity.WHITE);
        searchBtn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        DetailScreen.styleGlassButton(a, searchBtn, false, false);
        searchBtn.setOnFocusChangeListener(
                (v, hasFocus) -> DetailScreen.styleGlassButton(a, searchBtn, hasFocus, false));
        searchRow.addView(searchBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));

        // 2. Language filter tabs: [全部] [简体] [繁体] [双语] [英文]
        LinearLayout filterRow = a.row();
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams filterRowLp = new LinearLayout.LayoutParams(-1, -2);
        filterRowLp.topMargin = a.dp(10);
        filterRowLp.bottomMargin = a.dp(8);
        final String[] filterKeys = {"all", "chs", "cht", "bilingual", "eng"};
        final String[] filterLabels = {"全部", "简体", "繁体", "双语", "英文"};
        final String[] activeFilter = {"all"};
        final Button[] filterBtns = new Button[filterKeys.length];

        final List<KinoOnlineSubtitleClient.Result> allResults = new ArrayList<>();
        final LinearLayout listContainer = a.vertical();
        final TextView statusTv = a.text("准备搜索在线字幕…", 13f, 0xffc7cdd8);
        statusTv.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(6));
        final AppDialog[] dlgRef = {null};
        final int[] searchSeq = {0};
        final boolean[] downloading = {false};

        final Runnable[] renderListRef = {null};
        final Runnable refreshFilterStyles =
                () -> {
                    for (int i = 0; i < filterKeys.length; i++) {
                        boolean selected = filterKeys[i].equals(activeFilter[0]);
                        boolean focused = filterBtns[i].hasFocus();
                        GradientDrawable bg = new GradientDrawable();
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
            Button b = new Button(a);
            b.setText(filterLabels[i]);
            b.setAllCaps(false);
            b.setTextSize(12.5f);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
            b.setOnClickListener(
                    v -> {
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
        refreshFilterStyles.run();
        root.addView(filterRow, filterRowLp);
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        // 3. Scrollable candidate list
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        listContainer.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(4));
        scroll.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, a.dp(340)));

        renderListRef[0] =
                () -> {
                    listContainer.removeAllViews();
                    List<KinoOnlineSubtitleClient.Result> filtered = new ArrayList<>();
                    int xunleiCount = 0;
                    int openSubCount = 0;
                    for (KinoOnlineSubtitleClient.Result r : allResults) {
                        if ("迅雷".equals(r.provider)) xunleiCount++;
                        else if ("OpenSub".equals(r.provider)) openSubCount++;
                        if ("all".equals(activeFilter[0])
                                || activeFilter[0].equals(r.langBucket)
                                || ("chs".equals(activeFilter[0]) && "bilingual".equals(r.langBucket))) {
                            filtered.add(r);
                        }
                    }
                    if (filtered.isEmpty()) {
                        statusTv.setText(
                                allResults.isEmpty()
                                        ? "未检索到匹配字幕，可尝试缩短片名或改搜英文原名"
                                        : "当前语言筛选下无结果（全部共 " + allResults.size() + " 条）");
                        return;
                    }
                    StringBuilder st = new StringBuilder();
                    st.append("共 ").append(filtered.size()).append(" 条");
                    if (xunleiCount > 0 || openSubCount > 0) {
                        st.append("（迅雷 ").append(xunleiCount);
                        if (openSubCount > 0) st.append(" / OpenSub ").append(openSubCount);
                        st.append("）");
                    }
                    st.append(" · 点击即下载并切换");
                    statusTv.setText(st.toString());

                    for (int i = 0; i < filtered.size(); i++) {
                        final KinoOnlineSubtitleClient.Result item = filtered.get(i);
                        LinearLayout card = a.vertical();
                        card.setFocusable(true);
                        card.setClickable(true);
                        card.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
                        GradientDrawable cardBg = new GradientDrawable();
                        cardBg.setColor(0x14ffffff);
                        cardBg.setCornerRadius(a.dp(10));
                        cardBg.setStroke(a.dp(1), 0x24ffffff);
                        card.setBackground(cardBg);
                        card.setOnFocusChangeListener(
                                (v, hasFocus) -> {
                                    cardBg.setColor(hasFocus ? 0x38ffffff : 0x14ffffff);
                                    cardBg.setStroke(
                                            a.dp(hasFocus ? 2 : 1),
                                            hasFocus ? 0xffffffff : 0x24ffffff);
                                    v.setScaleX(hasFocus ? 1.012f : 1f);
                                    v.setScaleY(hasFocus ? 1.012f : 1f);
                                });

                        TextView titleTv = a.text(item.title, 13.5f, MainActivity.WHITE);
                        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
                        titleTv.setMaxLines(2);
                        titleTv.setEllipsize(TextUtils.TruncateAt.END);
                        card.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));

                        StringBuilder meta = new StringBuilder();
                        if (!item.provider.isEmpty()) {
                            meta.append("[").append(item.provider).append("] ");
                        }
                        meta.append(item.langLabel.isEmpty() ? "未知语言" : item.langLabel);
                        meta.append(" · ")
                                .append(item.format.toUpperCase(Locale.ROOT));
                        String matchBadge = item.durationMatchBadge(videoDurationMs);
                        if (!matchBadge.isEmpty()) {
                            meta.append(" · ").append(matchBadge);
                        }
                        TextView metaTv = a.text(meta.toString(), 12f, 0xffc7cdd8);
                        metaTv.setSingleLine(true);
                        metaTv.setEllipsize(TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                        mLp.topMargin = a.dp(3);
                        card.addView(metaTv, mLp);

                        card.setOnClickListener(
                                v -> {
                                    if (downloading[0]) return;
                                    downloading[0] = true;
                                    statusTv.setText("正在下载并挂载：" + item.title + "…");
                                    com.poixtig.kino.core.KinoExecutors.executeIo(
                                            () -> {
                                                try {
                                                    android.net.Uri subUri =
                                                            KinoOnlineSubtitleClient.downloadToCache(
                                                                    a, item);
                                                    String mime =
                                                            KinoOnlineSubtitleClient.mimeForFormat(
                                                                    item.format);
                                                    a.ui.post(
                                                            () -> {
                                                                downloading[0] = false;
                                                                if (a.isFinishing()
                                                                        || a.isDestroyed()) {
                                                                    return;
                                                                }
                                                                if (dlgRef[0] != null) {
                                                                    dlgRef[0].dismiss();
                                                                }
                                                                if (callback != null) {
                                                                    callback.onMounted(
                                                                            item, subUri, mime);
                                                                }
                                                            });
                                                } catch (Throwable err) {
                                                    a.ui.post(
                                                            () -> {
                                                                downloading[0] = false;
                                                                if (a.isFinishing()
                                                                        || a.isDestroyed()) {
                                                                    return;
                                                                }
                                                                statusTv.setText(
                                                                        "字幕下载失败，请换一条重试："
                                                                                + err.getMessage());
                                                            });
                                                }
                                            });
                                });

                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
                        cLp.bottomMargin = a.dp(6);
                        listContainer.addView(card, cLp);
                    }
                    if (listContainer.getChildCount() > 0) {
                        View first = listContainer.getChildAt(0);
                        first.post(first::requestFocus);
                    }
                };

        final Runnable executeSearch =
                () -> {
                    final String q =
                            input.getText() != null ? input.getText().toString().trim() : "";
                    if (q.isEmpty() && (imdbId == null || imdbId.trim().isEmpty())) {
                        statusTv.setText("请输入片名关键词后点击「搜索」");
                        return;
                    }
                    final int seq = ++searchSeq[0];
                    allResults.clear();
                    listContainer.removeAllViews();
                    statusTv.setText("正在检索「" + q + "」在线字幕（迅雷 / OpenSub）…");
                    com.poixtig.kino.core.KinoExecutors.executeIo(
                            () -> {
                                List<KinoOnlineSubtitleClient.Result> found =
                                        KinoOnlineSubtitleClient.search(
                                                q, imdbId, season, episode, videoDurationMs);
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.isDestroyed()
                                                    || seq != searchSeq[0]) {
                                                return;
                                            }
                                            allResults.clear();
                                            allResults.addAll(found);
                                            if (renderListRef[0] != null) renderListRef[0].run();
                                        });
                            });
                };

        searchBtn.setOnClickListener(v -> executeSearch.run());
        input.setOnEditorActionListener(
                (v, actionId, event) -> {
                    executeSearch.run();
                    return true;
                });

        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("在线搜索字幕")
                        .setWide(true)
                        .setView(root)
                        .setNegativeButton("关闭", null);
        dlgRef[0] = b.show();
        if (!defaultQuery.isEmpty() || (imdbId != null && !imdbId.trim().isEmpty())) {
            executeSearch.run();
        }
    }
}
