package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.*;

/**
 * QR LAN search input dialog/server helpers and TV recent search history + hot recommendations
 * discovery panel, extracted from {@link GlobalSearchScreen}.
 */
final class TvSearchDiscoverySupport {
    private static String cachedQrKey = "";
    private static Bitmap cachedQrBitmap;
    private static String activeCompanionSearchToken = "";

    private TvSearchDiscoverySupport() {}

    static String ensureQrServer(final GlobalSearchScreen host, boolean forceRefresh) throws Exception {
        final MainActivity a = host.a;
        synchronized (host.qrLock) {
            if (!forceRefresh
                    && host.qrServer != null
                    && !host.qrServer.expired()
                    && host.qrAddress != null
                    && !host.qrAddress.isEmpty()) {
                return host.qrAddress;
            }
            closeQrServer(host);
            final int generation = host.qrGeneration;
            String companionUrl =
                    KinoCompanionServer.isRunning() ? KinoCompanionServer.currentUrl() : "";
            if (!companionUrl.isEmpty()) {
                String curKw = host.keyboard == null ? "" : host.keyboard.query().trim();
                activeCompanionSearchToken =
                        KinoCompanionServer.registerActivePrompt(
                                "全局搜索",
                                "输入片名、演员或拼音首字母",
                                curKw,
                                (text, clear) ->
                                        a.ui.post(
                                                () -> {
                                                    if (!host.current()
                                                            || host.keyboard == null
                                                            || generation != host.qrGeneration) return;
                                                    String kw = clear || text == null ? "" : text.trim();
                                                    if (!clear && !kw.isEmpty()) {
                                                        if (host.qrDialog != null && host.qrDialog.isShowing()) {
                                                            host.qrDialog.dismiss();
                                                        }
                                                        TvQrInputHelper.dismissActive();
                                                    }
                                                    host.imeDraft.clear();
                                                    host.keyboard.set(kw);
                                                    host.changed();
                                                    if (!clear && !kw.isEmpty()) {
                                                        host.submit(true);
                                                        a.toast("已接收手机同步搜索：" + kw);
                                                    } else {
                                                        a.toast("已清空电视搜索框");
                                                    }
                                                }));
                host.qrAddress = companionUrl;
                return companionUrl;
            }
            String ip = PhoneConfigDialog.lanAddress();
            host.qrServer =
                    new SearchInputServer(
                            new SearchInputServer.Listener() {
                                @Override
                                public void onKeyword(String keyword, boolean submitNow) {
                                    a.ui.post(
                                            () -> {
                                                if (!host.current()
                                                        || host.keyboard == null
                                                        || generation != host.qrGeneration
                                                        || host.qrServer == null
                                                        || host.qrServer.expired()) return;
                                                if (submitNow) {
                                                    if (host.qrDialog != null && host.qrDialog.isShowing()) {
                                                        host.qrDialog.dismiss();
                                                    }
                                                    TvQrInputHelper.dismissActive();
                                                }
                                                host.imeDraft.clear();
                                                host.keyboard.set(keyword == null ? "" : keyword);
                                                host.changed();
                                                if (submitNow
                                                        && keyword != null
                                                        && !keyword.isEmpty()) {
                                                    host.submit(true);
                                                    a.toast("已接收手机输入：" + keyword);
                                                } else if (keyword == null || keyword.isEmpty()) {
                                                    a.toast("已清空电视搜索框");
                                                } else {
                                                    a.toast("已同步文字：" + keyword);
                                                }
                                            });
                                }

                                @Override
                                public List<String> recentKeywords() {
                                    return !host.current() || generation != host.qrGeneration || a.privateMode
                                            ? Collections.emptyList()
                                            : host.history();
                                }

                                @Override
                                public String currentKeyword() {
                                    return !host.current()
                                                    || generation != host.qrGeneration
                                                    || host.keyboard == null
                                            ? ""
                                            : host.keyboard.query().trim();
                                }
                            });
            host.qrAddress = host.qrServer.address(ip);
            return host.qrAddress;
        }
    }

    static Bitmap createQrBitmap(final GlobalSearchScreen host, String content, int sizePx) throws Exception {
        int px = Math.max(96, sizePx);
        String key = content + "|" + px;
        synchronized (host.qrLock) {
            if (key.equals(cachedQrKey) && cachedQrBitmap != null && !cachedQrBitmap.isRecycled()) {
                return cachedQrBitmap;
            }
        }
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px);
        int[] pixels = new int[px * px];
        for (int y = 0; y < px; y++) {
            for (int x = 0; x < px; x++) {
                pixels[y * px + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888);
        synchronized (host.qrLock) {
            cachedQrKey = key;
            cachedQrBitmap = bmp;
        }
        return bmp;
    }

    static void showQrDialog(final GlobalSearchScreen host, boolean forceRefresh) {
        final MainActivity a = host.a;
        if (!host.current()) return;
        if (host.qrDialog != null && host.qrDialog.isShowing()) {
            host.qrDialog.dismiss();
            host.qrDialog = null;
        }
        try {
            String address = ensureQrServer(host, forceRefresh);
            LinearLayout panel = a.vertical();
            panel.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView note =
                    a.text(
                            "手机与电视连接同一局域网，用手机相机或浏览器扫码即可直接输入中文、英文或拼音并推送到电视全站搜索。",
                            14,
                            MainActivity.MUTED);
            note.setLineSpacing(a.dp(4), 1f);
            panel.addView(note);
            a.gap(panel, 12);
            int qrSize = a.dp(186);
            ImageView qr = new ImageView(a);
            qr.setTag("search-qr-dialog-image");
            qr.setContentDescription("手机扫码输入搜索词二维码");
            qr.setImageBitmap(createQrBitmap(host, address, qrSize));
            qr.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
            qr.setBackground(a.bg(Color.WHITE, 12));
            panel.addView(qr, new LinearLayout.LayoutParams(qrSize + a.dp(16), qrSize + a.dp(16)));
            TextView url = a.text(address, 12, 0xff7cb8ff);
            url.setTag("search-qr-dialog-address");
            url.setGravity(Gravity.CENTER);
            url.setPadding(0, a.dp(10), 0, a.dp(4));
            panel.addView(url);
            panel.addView(a.text("二维码 10 分钟内有效 · 退出搜索页后自动停止监听", 12, MainActivity.MUTED));
            host.qrDialog =
                    new AppDialog.Builder(a)
                            .setTitle("手机扫码输入搜索词")
                            .setView(panel)
                            .setPositiveButton("刷新二维码", (d, w) -> showQrDialog(host, true))
                            .setNegativeButton("关闭", null)
                            .create();
            host.qrDialog.show();
            if (host.qrDialog.getButton(-2) != null) host.qrDialog.getButton(-2).requestFocus();
        } catch (Exception error) {
            a.toast("未检测到局域网连接，请确认电视已连接 Wi-Fi 或有线网络");
        }
    }

    static void closeQrServer(final GlobalSearchScreen host) {
        synchronized (host.qrLock) {
            host.qrGeneration++;
            if (!activeCompanionSearchToken.isEmpty()) {
                KinoCompanionServer.clearActivePrompt(activeCompanionSearchToken);
                activeCompanionSearchToken = "";
            }
            if (host.qrServer != null) {
                host.qrServer.close();
                host.qrServer = null;
            }
            host.qrAddress = "";
        }
    }


    static List<Cms.Video> collectTvHotRecommendations(final GlobalSearchScreen host) {
        final MainActivity a = host.a;
        TvCuratedHome.Catalog catalog = TvCuratedHome.peekOrSeed(a.privateMode ? null : a);
        List<Cms.Video> merged = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (catalog != null) {
            List<Cms.Video>[] pools =
                    new List[] {
                        catalog.hotDramas, catalog.hotMovies, catalog.hotAnime, catalog.hotVariety
                    };
            for (int round = 0; round < 3 && merged.size() < 8; round++) {
                for (List<Cms.Video> pool : pools) {
                    if (merged.size() >= 8) break;
                    if (pool == null || round >= pool.size()) continue;
                    Cms.Video v = pool.get(round);
                    if (v != null && v.title != null && !v.title.trim().isEmpty()) {
                        String key = TvSearchMatcher.normalizeStrict(v.title);
                        if (!key.isEmpty() && seen.add(key)) merged.add(v);
                    }
                }
            }
            for (List<Cms.Video> pool : pools) {
                if (pool == null) continue;
                for (Cms.Video v : pool) {
                    if (merged.size() >= 8) break;
                    if (v != null && v.title != null && !v.title.trim().isEmpty()) {
                        String key = TvSearchMatcher.normalizeStrict(v.title);
                        if (!key.isEmpty() && seen.add(key)) merged.add(v);
                    }
                }
            }
        }
        return merged;
    }

    static void showTvHistory(final GlobalSearchScreen host) {
        final MainActivity a = host.a;
        if (host.tvRecentContainer == null) return;
        if (host.tvResultRecycler != null) host.tvResultRecycler.setVisibility(View.GONE);
        if (host.tvStateContainer != null) host.tvStateContainer.setVisibility(View.GONE);
        if (host.tvFooterRow != null) host.tvFooterRow.setVisibility(View.GONE);
        if (host.filterScrollView != null) host.filterScrollView.setVisibility(View.GONE);
        if (host.tvRecentScroll != null) {
            host.tvRecentScroll.setVisibility(View.VISIBLE);
            host.tvRecentScroll.scrollTo(0, 0);
        }
        host.tvRecentContainer.removeAllViews();
        host.tvRecentContainer.setVisibility(View.VISIBLE);
        host.updateResultHeader();

        if (a.privateMode) {
            TextView priv = a.text("隐私模式已开启 · 不记录也不展示历史搜索词，仍可从下方热门推荐快速查找。", 13, GlobalSearchScreen.TEXT_SECONDARY);
            priv.setLineSpacing(a.dp(4), 1f);
            LinearLayout.LayoutParams privLp = new LinearLayout.LayoutParams(-1, -2);
            privLp.bottomMargin = a.dp(12);
            host.tvRecentContainer.addView(priv, privLp);
        } else {
            List<String> history = host.history();
            if (!history.isEmpty()) {
                LinearLayout recentHead = a.row();
                recentHead.setGravity(Gravity.CENTER_VERTICAL);
                recentHead.setClipChildren(false);
                recentHead.setClipToPadding(false);
                TextView recTitle = a.text("最近搜索", 14.5f, GlobalSearchScreen.TEXT_PRIMARY);
                recTitle.setTypeface(null, Typeface.BOLD);
                recTitle.setIncludeFontPadding(false);
                recentHead.addView(recTitle, new LinearLayout.LayoutParams(0, -2, 1));

                Button clearBtn =
                        host.makeTvActionPill(
                                "清除记录",
                                "search-clear-history",
                                false,
                                () -> {
                                    if (!host.current()) return;
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    host.showHistory();
                                    if (host.keyboard != null
                                            && TvSearchMatcher.isBlankQuery(host.keyboard.query())) {
                                        host.populateTvDefaultLeftSuggestions();
                                    }
                                });
                clearBtn.setTextSize(11.5f);
                clearBtn.setPadding(a.dp(12), 0, a.dp(12), 0);
                recentHead.addView(clearBtn, new LinearLayout.LayoutParams(-2, a.dp(30)));
                LinearLayout.LayoutParams rhLp = new LinearLayout.LayoutParams(-1, -2);
                rhLp.bottomMargin = a.dp(8);
                host.tvRecentContainer.addView(recentHead, rhLp);

                int perRow = host.columns >= 4 ? 4 : 3;
                LinearLayout chipRow = null;
                for (int i = 0; i < history.size(); i++) {
                    final String value = history.get(i);
                    final boolean isRowStart = (i % perRow == 0);
                    if (isRowStart) {
                        chipRow = a.row();
                        chipRow.setClipChildren(false);
                        chipRow.setClipToPadding(false);
                        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                        rLp.bottomMargin = a.dp(8);
                        host.tvRecentContainer.addView(chipRow, rLp);
                    }
                    final Button chip = new Button(a);
                    chip.setText(value);
                    chip.setTag("search-history:" + value);
                    chip.setAllCaps(false);
                    chip.setIncludeFontPadding(false);
                    chip.setStateListAnimator(null);
                    chip.setOutlineProvider(null);
                    chip.setSingleLine(true);
                    chip.setEllipsize(TextUtils.TruncateAt.END);
                    chip.setMaxWidth(a.dp(180));
                    chip.setMinWidth(a.dp(66));
                    chip.setMinimumWidth(a.dp(66));
                    chip.setMinHeight(0);
                    chip.setMinimumHeight(0);
                    chip.setTextSize(13f);
                    chip.setPadding(a.dp(15), 0, a.dp(15), 0);
                    final GradientDrawable bg = new GradientDrawable();
                    bg.setColor(GlobalSearchScreen.BG_FILTER);
                    bg.setCornerRadius(a.dp(17));
                    chip.setBackground(bg);
                    chip.setTextColor(GlobalSearchScreen.TEXT_PRIMARY);
                    UiCompat.setDefaultFocusHighlightEnabled(chip, false);
                    chip.setFocusable(true);
                    chip.setFocusableInTouchMode(true);
                    chip.setOnClickListener(
                            v -> {
                                if (!host.current()) return;
                                host.imeDraft.clear();
                                host.keyboard.set(value);
                                host.changed();
                                host.submit();
                            });
                    final FocusMotion.SpringHandle chipSpring =
                            FocusMotion.bindCustomSpring(
                                    a,
                                    chip,
                                    1.04f,
                                    p -> {
                                        bg.setColor(
                                                FocusMotion.lerpColor(
                                                        GlobalSearchScreen.BG_FILTER, TvV17Theme.FOCUS, p));
                                        chip.setTextColor(
                                                FocusMotion.lerpColor(
                                                        GlobalSearchScreen.TEXT_PRIMARY, GlobalSearchScreen.TEXT_ON_LIGHT, p));
                                    });
                    chip.setOnFocusChangeListener((v, focused) -> chipSpring.setFocused(focused));
                    if (isRowStart) {
                        chip.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                                        return host.restoreLeftFocus();
                                    }
                                    return false;
                                });
                    }
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-2, a.dp(34));
                    cLp.rightMargin = a.dp(9);
                    chipRow.addView(chip, cLp);
                }
            }
        }

        // Apple TV Trending / Hot Shows Discovery Grid (zero CMS source calls on blank search!)
        List<Cms.Video> hotList = collectTvHotRecommendations(host);
        if (!hotList.isEmpty()) {
            LinearLayout hotHead = a.row();
            hotHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView hotTitle = a.text("热门推荐", 15f, GlobalSearchScreen.TEXT_PRIMARY);
            hotTitle.setTypeface(null, Typeface.BOLD);
            hotTitle.setIncludeFontPadding(false);
            hotHead.addView(hotTitle, new LinearLayout.LayoutParams(-2, -2));
            TextView hotSub = a.text("  ·  热门剧集与电影，确认即搜", 11.5f, GlobalSearchScreen.TEXT_MUTED);
            hotSub.setSingleLine(true);
            hotSub.setEllipsize(TextUtils.TruncateAt.END);
            hotSub.setIncludeFontPadding(false);
            hotHead.addView(hotSub, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams hhLp = new LinearLayout.LayoutParams(-1, -2);
            hhLp.topMargin = a.dp(8);
            hhLp.bottomMargin = a.dp(10);
            host.tvRecentContainer.addView(hotHead, hhLp);

            final int hotCols = 2;
            LinearLayout row = null;
            for (int i = 0; i < hotList.size(); i++) {
                final Cms.Video item = hotList.get(i);
                final String hotQuery = item.title.trim();
                final boolean rowStart = (i % hotCols == 0);
                if (rowStart) {
                    row = a.row();
                    row.setClipChildren(false);
                    row.setClipToPadding(false);
                    LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                    rl.bottomMargin = a.dp(9);
                    host.tvRecentContainer.addView(row, rl);
                }
                final LinearLayout tile = a.row();
                tile.setTag("search-hot:" + hotQuery);
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(a.dp(13), a.dp(10), a.dp(13), a.dp(10));
                tile.setFocusable(true);
                tile.setFocusableInTouchMode(true);
                tile.setClickable(true);
                UiCompat.setDefaultFocusHighlightEnabled(tile, false);
                final GradientDrawable tileBg = new GradientDrawable();
                tileBg.setColor(GlobalSearchScreen.BG_HOT_CARD);
                tileBg.setCornerRadius(a.dp(13));
                tile.setBackground(tileBg);

                final int rankNum = i + 1;
                final int rankIdleColor = rankNum <= 3 ? 0xfff5c16c : GlobalSearchScreen.TEXT_MUTED;
                final TextView rankView =
                        a.text(String.format(Locale.ROOT, "%02d", rankNum), 14f, rankIdleColor);
                rankView.setTypeface(null, Typeface.BOLD);
                rankView.setIncludeFontPadding(false);
                LinearLayout.LayoutParams rkLp = new LinearLayout.LayoutParams(a.dp(28), -2);
                rkLp.rightMargin = a.dp(8);
                tile.addView(rankView, rkLp);

                LinearLayout textCol = a.vertical();
                final TextView nameView = a.text(hotQuery, 13.5f, GlobalSearchScreen.TEXT_PRIMARY);
                nameView.setTypeface(null, Typeface.BOLD);
                nameView.setSingleLine(true);
                nameView.setEllipsize(TextUtils.TruncateAt.END);
                nameView.setIncludeFontPadding(false);
                textCol.addView(nameView, new LinearLayout.LayoutParams(-1, -2));

                StringBuilder metaSb = new StringBuilder();
                if (item.year != null && !item.year.trim().isEmpty()) {
                    metaSb.append(item.year.trim());
                }
                if (item.genre != null && !item.genre.trim().isEmpty()) {
                    if (metaSb.length() > 0) metaSb.append(" · ");
                    metaSb.append(item.genre.trim());
                }
                if (item.doubanScore != null && !item.doubanScore.trim().isEmpty()) {
                    if (metaSb.length() > 0) metaSb.append(" · ");
                    metaSb.append("豆 ").append(item.doubanScore.trim());
                }
                final TextView subView =
                        a.text(metaSb.length() > 0 ? metaSb.toString() : "热门推荐", 11f, GlobalSearchScreen.TEXT_MUTED);
                subView.setSingleLine(true);
                subView.setEllipsize(TextUtils.TruncateAt.END);
                subView.setIncludeFontPadding(false);
                LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
                subLp.topMargin = a.dp(3);
                textCol.addView(subView, subLp);
                tile.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));

                final TextView chevron = a.text("›", 16f, GlobalSearchScreen.TEXT_MUTED);
                chevron.setIncludeFontPadding(false);
                LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(-2, -2);
                chevLp.leftMargin = a.dp(8);
                tile.addView(chevron, chevLp);

                tile.setContentDescription(hotQuery + " " + subView.getText());
                tile.setOnClickListener(
                        v -> {
                            if (!host.current()) return;
                            host.imeDraft.clear();
                            host.keyboard.set(hotQuery);
                            host.changed();
                            host.submit();
                        });
                final FocusMotion.SpringHandle tileSpring =
                        FocusMotion.bindCustomSpring(
                                a,
                                tile,
                                1.026f,
                                p -> {
                                    tileBg.setColor(
                                            FocusMotion.lerpColor(
                                                    GlobalSearchScreen.BG_HOT_CARD, TvV17Theme.FOCUS, p));
                                    rankView.setTextColor(
                                            FocusMotion.lerpColor(rankIdleColor, 0xffb4690e, p));
                                    nameView.setTextColor(
                                            FocusMotion.lerpColor(GlobalSearchScreen.TEXT_PRIMARY, GlobalSearchScreen.TEXT_ON_LIGHT, p));
                                    subView.setTextColor(
                                            FocusMotion.lerpColor(GlobalSearchScreen.TEXT_MUTED, 0xff465568, p));
                                    chevron.setTextColor(
                                            FocusMotion.lerpColor(GlobalSearchScreen.TEXT_MUTED, GlobalSearchScreen.TEXT_ON_LIGHT, p));
                                });
                tile.setOnFocusChangeListener((v, focused) -> tileSpring.setFocused(focused));
                if (rowStart) {
                    tile.setOnKeyListener(
                            (v, keyCode, event) -> {
                                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                        && event.getAction() == KeyEvent.ACTION_DOWN) {
                                    return host.restoreLeftFocus();
                                }
                                return false;
                            });
                }
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (rowStart) tLp.rightMargin = a.dp(10);
                row.addView(tile, tLp);
            }
            if (hotList.size() % hotCols != 0 && row != null) {
                row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }
    }
}
