// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Intent;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apple tvOS-style Local USB Hard Drive Poster Wall screen for Android TV. Automatically detects
 * mounted external drives, scans videos, groups movies & TV series, scrapes posters online (or
 * extracts offline video thumbnails), and launches native TV detail & playback screens.
 */
final class TvLocalDriveScreen {
    private static final int FILTER_ALL = 0;
    private static final int FILTER_MOVIES = 1;
    private static final int FILTER_SERIES = 2;

    private final MainActivity a;
    private List<LocalDriveScanner.DriveRoot> drives = new ArrayList<>();
    private List<LocalMediaLibrary.LocalVideoItem> allItems = new ArrayList<>();
    private String selectedDriveId = "";
    private int selectedFilter = FILTER_ALL;

    private TextView summaryBadge;
    private TextView statusLine;
    private LinearLayout controlsHost;
    private LinearLayout gridHost;
    private final Map<String, ImageView> posterViewsById = new HashMap<>();
    private final Map<String, TextView> badgeViewsById = new HashMap<>();
    private int screenTicket;

    TvLocalDriveScreen(MainActivity activity) {
        this.a = activity;
    }

    void show() {
        a.renderPage("", "");
        screenTicket = a.generation;
        if (a.body != null) {
            a.body.setPadding(a.dp(48), a.dp(24), a.dp(48), a.dp(44));
        }

        renderHeaderBar();
        a.gap(a.body, 14);

        controlsHost = a.vertical();
        controlsHost.setClipChildren(false);
        controlsHost.setClipToPadding(false);
        a.body.addView(controlsHost, new LinearLayout.LayoutParams(-1, -2));

        statusLine = a.text("正在检测已挂载的移动硬盘…", 13f, 0xb8ebebf5);
        statusLine.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(12));
        a.body.addView(statusLine, new LinearLayout.LayoutParams(-1, -2));

        gridHost = a.vertical();
        gridHost.setClipChildren(false);
        gridHost.setClipToPadding(false);
        a.body.addView(gridHost, new LinearLayout.LayoutParams(-1, -2));

        // Load cached library immediately for instant display, then run fresh USB scan
        allItems = new ArrayList<>(LocalMediaLibrary.loadCache(a));
        drives = LocalDriveScanner.discoverDrives(a);
        renderControlStrip();
        if (!allItems.isEmpty()) {
            renderPosterWall();
        }
        startDriveScan(false);
    }

    private void renderHeaderBar() {
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView heading = a.text("移动硬盘", 30, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(-2, -2));

        summaryBadge = a.text("本地影视海报墙", 12, 0xccebebf5);
        summaryBadge.setTypeface(null, Typeface.BOLD);
        summaryBadge.setPadding(a.dp(12), a.dp(5), a.dp(12), a.dp(5));
        summaryBadge.setBackground(
                TvV17Surface.rounded(0x22ffffff, a.dp(999), 0x2a818cf8, a.dp(1)));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = a.dp(14);
        header.addView(summaryBadge, pillLp);

        header.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));

        String clockText = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        TextView clock = a.text(clockText, 15.5f, 0xb8ebebf5);
        clock.setTypeface(null, Typeface.BOLD);
        header.addView(clock);
        a.body.addView(header, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderControlStrip() {
        controlsHost.removeAllViews();

        // Row 1: Drives & Actions
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(6));

        addPill(
                row,
                "全部硬盘 (" + drives.size() + ")",
                "local-drive:all",
                selectedDriveId.isEmpty(),
                () -> {
                    selectedDriveId = "";
                    renderControlStrip();
                    renderPosterWall();
                });

        for (final LocalDriveScanner.DriveRoot d : drives) {
            boolean active = d.id.equals(selectedDriveId);
            String label =
                    d.label
                            + (d.totalBytes > 0
                                    ? " · " + LocalDriveScanner.formatBytes(d.totalBytes)
                                    : "");
            addPill(
                    row,
                    label,
                    "local-drive:" + d.id,
                    active,
                    () -> {
                        selectedDriveId = d.id;
                        renderControlStrip();
                        renderPosterWall();
                    });
        }

        // Visual separator
        View sep = new View(a);
        sep.setBackgroundColor(0x28ffffff);
        LinearLayout.LayoutParams sepLp =
                new LinearLayout.LayoutParams(Math.max(1, a.dp(1)), a.dp(22));
        sepLp.leftMargin = a.dp(6);
        sepLp.rightMargin = a.dp(14);
        row.addView(sep, sepLp);

        // Filter pills
        addPill(
                row,
                "全部",
                "local-filter:all",
                selectedFilter == FILTER_ALL,
                () -> {
                    selectedFilter = FILTER_ALL;
                    renderControlStrip();
                    renderPosterWall();
                });
        addPill(
                row,
                "电影",
                "local-filter:movies",
                selectedFilter == FILTER_MOVIES,
                () -> {
                    selectedFilter = FILTER_MOVIES;
                    renderControlStrip();
                    renderPosterWall();
                });
        addPill(
                row,
                "剧集",
                "local-filter:series",
                selectedFilter == FILTER_SERIES,
                () -> {
                    selectedFilter = FILTER_SERIES;
                    renderControlStrip();
                    renderPosterWall();
                });

        // Action pills
        Button rescanBtn =
                addPill(row, "重新扫描", "local-action:rescan", false, () -> startDriveScan(true));
        addPill(row, "添加目录", "local-action:add-dir", false, this::openDirectoryPicker);
        if (!a.hasFullStoragePermission()) {
            addPill(
                    row,
                    "开启存储权限",
                    "local-action:permission",
                    false,
                    a::openTvStoragePermissionSettings);
        }

        scroll.addView(row, new FrameLayout.LayoutParams(-2, -2));
        controlsHost.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        if (a.tvInitialFocus == null) {
            a.tvInitialFocus = rescanBtn;
        }
    }

    private Button addPill(
            LinearLayout parent, String label, String tag, final boolean active, Runnable action) {
        final Button btn = a.button(label, tag, action);
        btn.setId(View.generateViewId());
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setTextSize(13f);
        btn.setMinHeight(a.dp(36));
        btn.setMinimumHeight(a.dp(36));
        btn.setPadding(a.dp(15), a.dp(6), a.dp(15), a.dp(6));
        KinoLocalDriveUiSupport.stylePill(a, btn, false, active);
        btn.setOnFocusChangeListener((v, f) -> KinoLocalDriveUiSupport.stylePill(a, btn, f, active));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(36));
        lp.rightMargin = a.dp(8);
        parent.addView(btn, lp);
        return btn;
    }

    private void startDriveScan(final boolean forceRescrape) {
        final int ticket = screenTicket;
        if (statusLine != null) {
            statusLine.setText("正在扫描已接入的移动硬盘与影视文件…");
            statusLine.setVisibility(View.VISIBLE);
        }
        a.worker.execute(
                () -> {
                    final List<LocalDriveScanner.DriveRoot> detected =
                            LocalDriveScanner.discoverDrives(a);
                    List<LocalDriveScanner.ScannedFile> scanned = new ArrayList<>();
                    for (LocalDriveScanner.DriveRoot d : detected) {
                        scanned.addAll(LocalDriveScanner.scanDrive(a, d));
                    }

                    Map<String, LocalMediaLibrary.LocalVideoItem> existingMap = new HashMap<>();
                    if (!forceRescrape) {
                        for (LocalMediaLibrary.LocalVideoItem old :
                                LocalMediaLibrary.loadCache(a)) {
                            existingMap.put(old.id, old);
                        }
                    }

                    final List<LocalMediaLibrary.LocalVideoItem> grouped =
                            LocalMediaLibrary.groupScannedFiles(scanned, existingMap);
                    LocalMediaLibrary.saveCache(a, grouped);

                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed() || ticket != a.generation) {
                                    return;
                                }
                                drives = detected;
                                allItems = grouped;
                                updateSummaryBadge();
                                renderControlStrip();
                                renderPosterWall();

                                if (grouped.isEmpty()) {
                                    if (statusLine != null) {
                                        statusLine.setText(
                                                KinoLocalDriveUiSupport.formatEmptyScanStatus(
                                                        a.hasFullStoragePermission(),
                                                        detected.size()));
                                    }
                                    return;
                                }

                                int unscraped = 0;
                                for (LocalMediaLibrary.LocalVideoItem it : grouped) {
                                    if (!it.scrapedOnline || it.posterUrl.isEmpty()) unscraped++;
                                }
                                if (unscraped > 0) {
                                    if (statusLine != null) {
                                        statusLine.setText(
                                                "已发现 "
                                                        + grouped.size()
                                                        + " 部本地影视，正在自动刮削海报墙（剩余 "
                                                        + unscraped
                                                        + " 部）…");
                                    }
                                    LocalMediaScraper.scrapeMissingAsync(
                                            a,
                                            grouped,
                                            ticket,
                                            a,
                                            new LocalMediaScraper.ProgressCallback() {
                                                @Override
                                                public void onItemScraped(
                                                        LocalMediaLibrary.LocalVideoItem item,
                                                        int completed,
                                                        int total) {
                                                    if (a.isFinishing()
                                                            || a.isDestroyed()
                                                            || ticket != a.generation
                                                            || item == null) {
                                                        return;
                                                    }
                                                    ImageView iv = posterViewsById.get(item.id);
                                                    if (iv != null && !item.posterUrl.isEmpty()) {
                                                        ImageLoader.poster(
                                                                a, item.posterUrl, iv, false);
                                                    }
                                                    TextView bv = badgeViewsById.get(item.id);
                                                    if (bv != null && item.doubanScore > 0.1) {
                                                        bv.setText(
                                                                String.format(
                                                                        Locale.US,
                                                                        "豆 %.1f",
                                                                        item.doubanScore));
                                                        bv.setVisibility(View.VISIBLE);
                                                    }
                                                    if (statusLine != null) {
                                                        statusLine.setText(
                                                                "正在自动生成海报墙："
                                                                        + completed
                                                                        + " / "
                                                                        + total);
                                                    }
                                                }

                                                @Override
                                                public void onAllComplete(
                                                        List<LocalMediaLibrary.LocalVideoItem>
                                                                items) {
                                                    if (a.isFinishing()
                                                            || a.isDestroyed()
                                                            || ticket != a.generation) {
                                                        return;
                                                    }
                                                    int count = items != null ? items.size() : 0;
                                                    if (statusLine != null) {
                                                        statusLine.setText(
                                                                "海报墙已就绪 · 共 "
                                                                        + count
                                                                        + " 部本地影视（点击海报即可播放或手动微调刮削）");
                                                    }
                                                }
                                            });
                                } else if (statusLine != null) {
                                    statusLine.setText(
                                            "海报墙已就绪 · 共 "
                                                    + grouped.size()
                                                    + " 部本地影视（来自 "
                                                    + Math.max(1, detected.size())
                                                    + " 个外接存储）");
                                }
                            });
                });
    }

    private void updateSummaryBadge() {
        if (summaryBadge == null) return;
        summaryBadge.setText(KinoLocalDriveUiSupport.formatSummaryBadge(drives.size(), allItems));
    }

    private List<LocalMediaLibrary.LocalVideoItem> filteredItems() {
        return KinoLocalDriveUiSupport.filteredItems(
                allItems, selectedDriveId, selectedFilter, FILTER_MOVIES, FILTER_SERIES);
    }

    private void renderPosterWall() {
        gridHost.removeAllViews();
        posterViewsById.clear();
        badgeViewsById.clear();

        List<LocalMediaLibrary.LocalVideoItem> items = filteredItems();
        if (items.isEmpty()) {
            LinearLayout emptyBox = a.vertical();
            emptyBox.setGravity(Gravity.CENTER);
            emptyBox.setPadding(a.dp(32), a.dp(36), a.dp(32), a.dp(36));
            emptyBox.setBackground(
                    TvV17Surface.rounded(0x4d151b26, a.dp(20), 0x22ffffff, Math.max(1, a.dp(1))));

            TextView title =
                    a.text(drives.isEmpty() ? "请接入移动硬盘或 U 盘" : "当前筛选下暂无本地影视", 18f, TvV17Theme.TEXT);
            title.setTypeface(null, Typeface.BOLD);
            emptyBox.addView(title);

            TextView sub =
                    a.text(
                            "支持自动扫描 MP4 / MKV / AVI / TS / RMVB 等本地影片与外挂字幕，自动识别电影与剧集并生成高清海报墙。",
                            13.5f,
                            0xa8ebebf5);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, a.dp(10), 0, a.dp(18));
            emptyBox.addView(sub);

            LinearLayout btnRow = a.row();
            btnRow.setGravity(Gravity.CENTER);
            Button primary =
                    addPill(
                            btnRow,
                            "立即扫描硬盘",
                            "local-empty-rescan",
                            true,
                            () -> startDriveScan(true));
            addPill(btnRow, "手动选择目录", "local-empty-add", false, this::openDirectoryPicker);
            if (!a.hasFullStoragePermission()) {
                addPill(
                        btnRow,
                        "开启全部文件权限",
                        "local-empty-perm",
                        false,
                        a::openTvStoragePermissionSettings);
            }
            emptyBox.addView(btnRow, new LinearLayout.LayoutParams(-2, -2));
            gridHost.addView(emptyBox, new LinearLayout.LayoutParams(-1, -2));
            a.tvInitialFocus = primary;
            return;
        }

        int[] metrics = KinoLocalDriveUiSupport.computePosterGridMetrics(a);
        int cols = metrics[0];
        int gap = metrics[1];
        int posterH = metrics[3];

        View firstCard = null;
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                row = a.row();
                row.setGravity(Gravity.TOP);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = a.dp(20);
                gridHost.addView(row, rlp);
            }
            final LocalMediaLibrary.LocalVideoItem item = items.get(i);
            View card =
                    KinoLocalDriveUiSupport.buildPosterCard(
                            a, item, posterH, posterViewsById, badgeViewsById);
            if (firstCard == null) firstCard = card;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i % cols < cols - 1) clp.rightMargin = gap;
            row.addView(card, clp);
        }
        if (row != null) {
            int rem = items.size() % cols;
            if (rem > 0) {
                for (int k = rem; k < cols; k++) {
                    View spacer = new View(a);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, 1, 1f);
                    if (k < cols - 1) slp.rightMargin = gap;
                    row.addView(spacer, slp);
                }
            }
        }
        if (firstCard != null) {
            a.tvInitialFocus = firstCard;
        }
    }

    private void openDirectoryPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            a.startActivityForResult(intent, LocalDriveScanner.REQ_LOCAL_DRIVE_TREE);
        } catch (Throwable err) {
            a.toast("当前电视系统不支持文件夹选择器，请直接开启「全部文件访问权限」后自动扫描硬盘");
            a.openTvStoragePermissionSettings();
        }
    }

    static void onTreeSelected(MainActivity a, Intent data) {
        KinoLocalDriveUiSupport.onTreeSelected(a, data);
    }
}
