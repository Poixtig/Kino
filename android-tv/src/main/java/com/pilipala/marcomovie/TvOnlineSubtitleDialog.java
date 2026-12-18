package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TMDB-scrape-style online subtitle search, multi-provider filtering, 1-click best-match,
 * phone QR file upload, and instant session-cached switching modal for Kino TV.
 *
 * <p>Uses Kino's monochrome frosted liquid glass aesthetic (zero pictorial emojis, crisp white
 * focus ring, D-pad friendly navigation).
 */
final class TvOnlineSubtitleDialog {
    interface Callback {
        void onMounted(
                KinoOnlineSubtitleClient.Result picked,
                android.net.Uri localUri,
                String mime,
                boolean fromPhoneUpload);

        void onClearSaved();
    }

    private interface ResultAction {
        void run(KinoOnlineSubtitleClient.Result item);
    }

    private static final class CachedSession {
        final String query;
        final List<KinoOnlineSubtitleClient.Result> results;

        CachedSession(String query, List<KinoOnlineSubtitleClient.Result> results) {
            this.query = query;
            this.results = results;
        }
    }

    // Small bounded in-memory cache so reopening the dialog on the same video is instant (0ms).
    private static final Map<String, CachedSession> SESSION_CACHE =
            new LinkedHashMap<String, CachedSession>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedSession> eldest) {
                    return size() > 12;
                }
            };

    private TvOnlineSubtitleDialog() {}

    static void show(
            final MainActivity a,
            final String videoCacheKey,
            final String initialQuery,
            final List<String> quickQueries,
            final String imdbId,
            final int season,
            final int episode,
            final long videoDurationMs,
            final SubtitlePreferenceStore.ExternalBinding currentSaved,
            final Callback callback) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final String cacheKey = videoCacheKey == null ? "" : videoCacheKey.trim();
        final CachedSession cached = cacheKey.isEmpty() ? null : SESSION_CACHE.get(cacheKey);
        final String defaultQuery =
                cached != null && !cached.query.isEmpty()
                        ? cached.query
                        : (initialQuery == null ? "" : initialQuery.trim());

        final LinearLayout root = a.vertical();
        root.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        root.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(4));

        final AppDialog[] dlgRef = {null};
        final boolean[] downloading = {false};
        final TextView statusTv = a.text("准备搜索在线字幕…", 12.5f, 0xffc7cdd8);
        statusTv.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        // 1. Search input row (with QR keyword input + phone local subtitle upload)
        LinearLayout searchRow = a.row();
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setHint("输入片名关键词，或点右侧扫码从手机传字幕");
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setTextSize(14f);
        input.setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9));
        input.setBackground(a.bg(0x26ffffff, 12));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, -2, 1f);
        inLp.rightMargin = a.dp(10);

        RemoteInputServer.FileListener uploadListener =
                (fileName, data) -> {
                    final android.net.Uri savedUri =
                            KinoOnlineSubtitleClient.saveUploadedSubtitle(a, fileName, data);
                    final String ext =
                            fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".ass")
                                    ? "ass"
                                    : (fileName != null
                                                    && fileName.toLowerCase(Locale.ROOT)
                                                            .endsWith(".vtt")
                                            ? "vtt"
                                            : "srt");
                    final String mime = KinoOnlineSubtitleClient.mimeForFormat(ext);
                    final String cleanName =
                            fileName == null || fileName.trim().isEmpty()
                                    ? "手机上传字幕." + ext
                                    : fileName.trim();
                    final KinoOnlineSubtitleClient.Result uploaded =
                            new KinoOnlineSubtitleClient.Result(
                                    cleanName, "手机上传", KinoOnlineSubtitleClient.LANG_ALL, ext, "", "手机上传", 0L, 999);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) return;
                                if (dlgRef[0] != null) dlgRef[0].dismiss();
                                if (callback != null) {
                                    callback.onMounted(uploaded, savedUri, mime, true);
                                }
                            });
                    return "已上传并挂载字幕：" + cleanName;
                };

        searchRow.addView(
                TvQrInputHelper.wrapWithFileUpload(
                        a,
                        input,
                        "在线字幕搜索或手机上传",
                        false,
                        ".srt,.ass,.ssa,.vtt,.zip",
                        "可输入片名关键词，或直接上传本地 .srt / .ass / .vtt / .zip 字幕文件",
                        uploadListener,
                        null),
                inLp);

        Button searchBtn = makeActionChip(a, "搜索", true);
        searchBtn.setPadding(a.dp(16), a.dp(9), a.dp(16), a.dp(9));
        searchRow.addView(searchBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));

        // State holders
        final String[] activeProvider = {KinoOnlineSubtitleClient.PROVIDER_ALL};
        final String[] activeLang = {KinoOnlineSubtitleClient.LANG_ALL};
        final int[] searchSeq = {0};
        final List<KinoOnlineSubtitleClient.Result> allResults = new ArrayList<>();
        final LinearLayout listContainer = a.vertical();
        final Runnable[] renderListRef = {null};
        final Runnable[] executeSearchRef = {null};

        // 2. Quick keyword chips + 1-click actions row
        HorizontalScrollView quickScroll = new HorizontalScrollView(a);
        quickScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actionRow = a.row();
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(a.dp(2), a.dp(6), a.dp(2), a.dp(4));

        Button smartPickBtn = makeActionChip(a, "一键匹配最佳", true);
        actionRow.addView(smartPickBtn, chipLp(a, 0));

        Button refreshBtn = makeActionChip(a, "重新搜索", false);
        actionRow.addView(refreshBtn, chipLp(a, 6));

        if (currentSaved != null) {
            Button clearBtn = makeActionChip(a, "清除本片记忆", false);
            clearBtn.setOnClickListener(
                    v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (callback != null) callback.onClearSaved();
                    });
            actionRow.addView(clearBtn, chipLp(a, 6));
        }

        final String savedStats = KinoOnlineSubtitleClient.savedSubtitleSummary(a);
        if (!savedStats.isEmpty()) {
            Button pruneBtn = makeActionChip(a, "清理缓存(" + savedStats + ")", false);
            pruneBtn.setOnClickListener(
                    v -> {
                        String keep = currentSaved != null ? currentSaved.localPath : "";
                        int removed = KinoOnlineSubtitleClient.clearSavedSubtitleFiles(a, keep);
                        pruneBtn.setVisibility(View.GONE);
                        statusTv.setText(
                                removed > 0
                                        ? ("已清理 " + removed + " 份本地旧字幕缓存（保留当前挂载字幕）")
                                        : "没有可清理的旧字幕缓存");
                    });
            actionRow.addView(pruneBtn, chipLp(a, 6));
        }

        if (quickQueries != null && !quickQueries.isEmpty()) {
            for (int i = 0; i < Math.min(quickQueries.size(), 4); i++) {
                final String qChip = quickQueries.get(i);
                if (qChip == null || qChip.trim().isEmpty()) continue;
                String label = qChip.length() > 14 ? (qChip.substring(0, 13) + "…") : qChip;
                Button qb = makeActionChip(a, "搜: " + label, false);
                qb.setOnClickListener(
                        v -> {
                            input.setText(qChip);
                            if (executeSearchRef[0] != null) executeSearchRef[0].run();
                        });
                actionRow.addView(qb, chipLp(a, 6));
            }
        }
        quickScroll.addView(actionRow);
        root.addView(quickScroll, new LinearLayout.LayoutParams(-1, -2));

        // 3. Provider filter pills row
        final String[][] providerSpecs = {
            {KinoOnlineSubtitleClient.PROVIDER_ALL, "全部来源"},
            {KinoOnlineSubtitleClient.PROVIDER_XUNLEI, "迅雷"},
            {KinoOnlineSubtitleClient.PROVIDER_OPENSUB, "OpenSub"},
            {KinoOnlineSubtitleClient.PROVIDER_SUBCAT, "SubtitleCat"},
            {KinoOnlineSubtitleClient.PROVIDER_YIFY, "YIFY"},
        };
        final List<Button> providerButtons = new ArrayList<>();
        HorizontalScrollView provScroll = new HorizontalScrollView(a);
        provScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout provRow = a.row();
        provRow.setGravity(Gravity.CENTER_VERTICAL);
        provRow.setPadding(a.dp(2), a.dp(3), a.dp(2), a.dp(3));

        // 4. Language filter pills row
        final String[][] langSpecs = {
            {KinoOnlineSubtitleClient.LANG_ALL, "全部语言"},
            {KinoOnlineSubtitleClient.LANG_CHS, "简体"},
            {KinoOnlineSubtitleClient.LANG_CHT, "繁体"},
            {KinoOnlineSubtitleClient.LANG_BILINGUAL, "双语"},
            {KinoOnlineSubtitleClient.LANG_ENG, "英文"},
        };
        final List<Button> langButtons = new ArrayList<>();
        HorizontalScrollView langScroll = new HorizontalScrollView(a);
        langScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout langRow = a.row();
        langRow.setGravity(Gravity.CENTER_VERTICAL);
        langRow.setPadding(a.dp(2), a.dp(3), a.dp(2), a.dp(4));

        final Runnable updatePillStyles =
                () -> {
                    for (int i = 0; i < providerButtons.size(); i++) {
                        String key = providerSpecs[i][0];
                        int cnt = 0;
                        if (KinoOnlineSubtitleClient.PROVIDER_ALL.equals(key)) {
                            cnt = allResults.size();
                        } else {
                            for (KinoOnlineSubtitleClient.Result r : allResults) {
                                if (key.equals(r.provider)) cnt++;
                            }
                        }
                        Button b = providerButtons.get(i);
                        b.setText(cnt > 0 ? (providerSpecs[i][1] + " " + cnt) : providerSpecs[i][1]);
                        stylePill(a, b, key.equals(activeProvider[0]), b.hasFocus());
                    }
                    for (int i = 0; i < langButtons.size(); i++) {
                        boolean sel = langSpecs[i][0].equals(activeLang[0]);
                        Button b = langButtons.get(i);
                        stylePill(a, b, sel, b.hasFocus());
                    }
                };

        for (int i = 0; i < providerSpecs.length; i++) {
            final String key = providerSpecs[i][0];
            Button b = makeFilterPill(a, providerSpecs[i][1]);
            b.setOnFocusChangeListener((v, hasFocus) -> updatePillStyles.run());
            b.setOnClickListener(
                    v -> {
                        activeProvider[0] = key;
                        updatePillStyles.run();
                        if (renderListRef[0] != null) renderListRef[0].run();
                    });
            providerButtons.add(b);
            provRow.addView(b, chipLp(a, i == 0 ? 0 : 6));
        }
        provScroll.addView(provRow);
        root.addView(provScroll, new LinearLayout.LayoutParams(-1, -2));

        for (int i = 0; i < langSpecs.length; i++) {
            final String key = langSpecs[i][0];
            Button b = makeFilterPill(a, langSpecs[i][1]);
            b.setOnFocusChangeListener((v, hasFocus) -> updatePillStyles.run());
            b.setOnClickListener(
                    v -> {
                        activeLang[0] = key;
                        updatePillStyles.run();
                        if (renderListRef[0] != null) renderListRef[0].run();
                    });
            langButtons.add(b);
            langRow.addView(b, chipLp(a, i == 0 ? 0 : 6));
        }
        langScroll.addView(langRow);
        root.addView(langScroll, new LinearLayout.LayoutParams(-1, -2));
        updatePillStyles.run();

        // 5. Status bar
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        // 6. Scrollable candidate list
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        listContainer.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(4));
        scroll.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, a.dp(300)));

        // Helper to download and mount a chosen result
        final ResultAction mountItem =
                item -> {
                    if (item == null || downloading[0]) return;
                    downloading[0] = true;
                    statusTv.setText("正在下载并保存挂载：" + item.title + "…");
                    com.poixtig.kino.core.KinoExecutors.executeIo(
                            () -> {
                                try {
                                    android.net.Uri subUri =
                                            KinoOnlineSubtitleClient.downloadToPersistent(a, item);
                                    String mime =
                                            KinoOnlineSubtitleClient.mimeForFormat(item.format);
                                    a.ui.post(
                                            () -> {
                                                downloading[0] = false;
                                                if (a.isFinishing() || a.isDestroyed()) return;
                                                if (dlgRef[0] != null) dlgRef[0].dismiss();
                                                if (callback != null) {
                                                    callback.onMounted(item, subUri, mime, false);
                                                }
                                            });
                                } catch (Throwable err) {
                                    a.ui.post(
                                            () -> {
                                                downloading[0] = false;
                                                if (a.isFinishing() || a.isDestroyed()) return;
                                                statusTv.setText(
                                                        "字幕下载失败，请换一条重试："
                                                                + err.getMessage());
                                            });
                                }
                            });
                };

        smartPickBtn.setOnClickListener(
                v -> {
                    List<KinoOnlineSubtitleClient.Result> filtered =
                            filterResults(allResults, activeProvider[0], activeLang[0]);
                    if (filtered.isEmpty()) {
                        filtered = allResults;
                    }
                    if (filtered.isEmpty()) {
                        statusTv.setText("暂无可匹配字幕，请先搜索或修改片名关键词");
                        return;
                    }
                    mountItem.run(filtered.get(0));
                });

        renderListRef[0] =
                () -> {
                    updatePillStyles.run();
                    listContainer.removeAllViews();
                    List<KinoOnlineSubtitleClient.Result> filtered =
                            filterResults(allResults, activeProvider[0], activeLang[0]);
                    if (filtered.isEmpty()) {
                        statusTv.setText(
                                allResults.isEmpty()
                                        ? "未找到匹配的在线字幕，可点击上方快捷词、修改片名或扫码上传本地字幕"
                                        : "当前筛选条件下无字幕，可切换上方来源或语言胶囊");
                        return;
                    }
                    String savedHint =
                            currentSaved != null && !currentSaved.title.isEmpty()
                                    ? (" · 已记忆: " + trimShort(currentSaved.title, 16))
                                    : "";
                    String syncBadge =
                            (!a.privateMode && CloudSyncDialog.isConfigured(a))
                                    ? "云同步已开启 · 选中自动上传"
                                    : "仅本地记忆（可在设置开 WebDAV 云同步）";
                    statusTv.setText(
                            "共 "
                                    + allResults.size()
                                    + " 条（显示 "
                                    + filtered.size()
                                    + " 条）· "
                                    + syncBadge
                                    + savedHint);

                    final String mountedUrl = currentSaved != null ? currentSaved.url : "";
                    for (int i = 0; i < filtered.size(); i++) {
                        final KinoOnlineSubtitleClient.Result item = filtered.get(i);
                        final boolean isCurrent =
                                !mountedUrl.isEmpty() && mountedUrl.equals(item.url);

                        LinearLayout card = a.vertical();
                        card.setFocusable(true);
                        card.setClickable(true);
                        card.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
                        final GradientDrawable cardBg = new GradientDrawable();
                        cardBg.setColor(isCurrent ? 0x2cffffff : 0x18ffffff);
                        cardBg.setCornerRadius(a.dp(10));
                        cardBg.setStroke(a.dp(1), isCurrent ? 0xaaffffff : 0x24ffffff);
                        card.setBackground(cardBg);
                        card.setOnFocusChangeListener(
                                (v, hasFocus) -> {
                                    cardBg.setColor(
                                            hasFocus
                                                    ? 0x38ffffff
                                                    : (isCurrent ? 0x2cffffff : 0x18ffffff));
                                    cardBg.setStroke(
                                            a.dp(hasFocus ? 2 : 1),
                                            hasFocus
                                                    ? 0xffffffff
                                                    : (isCurrent ? 0xaaffffff : 0x24ffffff));
                                });

                        String titlePrefix = isCurrent ? "✓ 当前已挂载 · " : "";
                        TextView titleTv =
                                a.text(titlePrefix + item.title, 13.5f, MainActivity.WHITE);
                        titleTv.setTypeface(null, Typeface.BOLD);
                        titleTv.setMaxLines(1);
                        titleTv.setEllipsize(TextUtils.TruncateAt.END);
                        card.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));

                        StringBuilder meta = new StringBuilder();
                        if (!item.provider.isEmpty()) {
                            meta.append("[").append(item.provider).append("] ");
                        }
                        meta.append(item.langLabel.isEmpty() ? "未知语言" : item.langLabel);
                        meta.append(" · ").append(item.format.toUpperCase(Locale.ROOT));
                        String matchBadge = item.durationMatchBadge(videoDurationMs);
                        if (!matchBadge.isEmpty()) {
                            meta.append(" · ").append(matchBadge);
                        }
                        TextView metaTv = a.text(meta.toString(), 12f, 0xffc7cdd8);
                        metaTv.setMaxLines(1);
                        metaTv.setEllipsize(TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                        mLp.topMargin = a.dp(3);
                        card.addView(metaTv, mLp);

                        card.setOnClickListener(v -> mountItem.run(item));

                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
                        cLp.bottomMargin = a.dp(6);
                        listContainer.addView(card, cLp);
                    }
                    if (listContainer.getChildCount() > 0) {
                        View first = listContainer.getChildAt(0);
                        first.post(first::requestFocus);
                    }
                };

        executeSearchRef[0] =
                () -> {
                    final String q =
                            input.getText() != null ? input.getText().toString().trim() : "";
                    if (q.isEmpty() && (imdbId == null || imdbId.trim().isEmpty())) {
                        statusTv.setText("请输入片名关键词后点击「搜索」，或扫码上传本地字幕");
                        return;
                    }
                    final int seq = ++searchSeq[0];
                    allResults.clear();
                    listContainer.removeAllViews();
                    updatePillStyles.run();
                    statusTv.setText("正在并发检索「" + q + "」（迅雷 / OpenSub / SubtitleCat / YIFY）…");
                    com.poixtig.kino.core.KinoExecutors.executeIo(
                            () -> {
                                List<KinoOnlineSubtitleClient.Result> found =
                                        KinoOnlineSubtitleClient.search(
                                                q, imdbId, season, episode, videoDurationMs);
                                if (!cacheKey.isEmpty() && !found.isEmpty()) {
                                    synchronized (SESSION_CACHE) {
                                        SESSION_CACHE.put(cacheKey, new CachedSession(q, found));
                                    }
                                }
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

        searchBtn.setOnClickListener(v -> executeSearchRef[0].run());
        refreshBtn.setOnClickListener(v -> executeSearchRef[0].run());
        input.setOnEditorActionListener(
                (v, actionId, event) -> {
                    executeSearchRef[0].run();
                    return true;
                });

        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("在线搜索与管理字幕")
                        .setWide(true)
                        .setView(root)
                        .setNegativeButton("关闭", null);
        dlgRef[0] = b.show();

        // Instant display from session cache if reopening on the same video
        if (cached != null && !cached.results.isEmpty()) {
            allResults.addAll(cached.results);
            renderListRef[0].run();
        } else if (!defaultQuery.isEmpty() || (imdbId != null && !imdbId.trim().isEmpty())) {
            executeSearchRef[0].run();
        }
    }

    private static List<KinoOnlineSubtitleClient.Result> filterResults(
            List<KinoOnlineSubtitleClient.Result> all, String providerKey, String langKey) {
        List<KinoOnlineSubtitleClient.Result> out = new ArrayList<>();
        for (KinoOnlineSubtitleClient.Result r : all) {
            if (!KinoOnlineSubtitleClient.PROVIDER_ALL.equals(providerKey)
                    && !providerKey.equals(r.provider)) {
                continue;
            }
            if (!KinoOnlineSubtitleClient.LANG_ALL.equals(langKey)
                    && !langKey.equals(r.langBucket)) {
                continue;
            }
            out.add(r);
        }
        return out;
    }

    private static Button makeActionChip(MainActivity a, String text, boolean primary) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(12f);
        b.setTextColor(MainActivity.WHITE);
        b.setTypeface(null, primary ? Typeface.BOLD : Typeface.NORMAL);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(a.dp(11), a.dp(5), a.dp(11), a.dp(5));
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(16));
        bg.setColor(primary ? 0x36ffffff : 0x18ffffff);
        bg.setStroke(a.dp(1), primary ? 0x99ffffff : 0x2cffffff);
        b.setBackground(bg);
        b.setOnFocusChangeListener(
                (v, hasFocus) -> {
                    bg.setColor(hasFocus ? 0x48ffffff : (primary ? 0x36ffffff : 0x18ffffff));
                    bg.setStroke(
                            a.dp(hasFocus ? 2 : 1),
                            hasFocus ? 0xffffffff : (primary ? 0x99ffffff : 0x2cffffff));
                });
        return b;
    }

    private static Button makeFilterPill(MainActivity a, String text) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(12f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(a.dp(11), a.dp(5), a.dp(11), a.dp(5));
        return b;
    }

    private static void stylePill(MainActivity a, Button b, boolean selected, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(16));
        if (focused) {
            bg.setColor(selected ? 0x48ffffff : 0x30ffffff);
            bg.setStroke(a.dp(2), 0xffffffff);
            b.setTextColor(MainActivity.WHITE);
        } else if (selected) {
            bg.setColor(0x36ffffff);
            bg.setStroke(a.dp(1), 0xb8ffffff);
            b.setTextColor(MainActivity.WHITE);
        } else {
            bg.setColor(0x16ffffff);
            bg.setStroke(a.dp(1), 0x28ffffff);
            b.setTextColor(0xffc7cdd8);
        }
        b.setBackground(bg);
    }

    private static LinearLayout.LayoutParams chipLp(MainActivity a, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (leftMarginDp > 0) lp.leftMargin = a.dp(leftMarginDp);
        return lp;
    }

    private static String trimShort(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? (s.substring(0, max - 1) + "…") : s;
    }
}
