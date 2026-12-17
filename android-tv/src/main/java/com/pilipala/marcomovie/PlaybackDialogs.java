package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/**
 * Playback subtitle style/adjuster drawers and per-video intro/outro skip records and dialogs
 * extracted from {@link PlaybackControls}.
 */
final class PlaybackDialogs {
    private PlaybackDialogs() {}


    static void showQuickSidePanel(final MainActivity a, final PlaybackControls controls) {
        if (a == null || controls == null || a.isFinishing() || a.isDestroyed()) return;
        final Dialog drawer = new TvRemoteDialog(a);
        drawer.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (drawer.getWindow() != null) {
            drawer.getWindow().getDecorView().setTag("app-dialog");
            drawer.getWindow()
                    .setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            drawer.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            drawer.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }

        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(0x38000000);
        root.setOnClickListener(v -> drawer.dismiss());

        LinearLayout sheet = a.vertical();
        sheet.setPadding(a.dp(20), a.dp(22), a.dp(20), a.dp(22));
        sheet.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));
        sheet.setClickable(true);

        TextView head = a.text("快捷面板", 18, 0xFFE6E8EC);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        sheet.addView(head);
        a.gap(sheet, 4);
        sheet.addView(a.text("按左键或返回键关闭", 14, MainActivity.MUTED));
        a.gap(sheet, 14);

        int engMode = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        String engLabel =
                engMode == 3 ? "MPV" : (engMode == 2 ? "IJK" : (engMode == 1 ? "系统" : "Exo"));

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = a.vertical();

        final Button[] firstBtn = {null};
        final java.util.List<Button> allBtns = new ArrayList<>();

        Runnable addSection = null;
        TextView sec1 = a.text("观影快捷切换", 14, MainActivity.MUTED);
        sec1.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams sec1Lp = new LinearLayout.LayoutParams(-1, -2);
        sec1Lp.bottomMargin = a.dp(8);
        list.addView(sec1, sec1Lp);

        String[] viewLabels = {
            "音轨切换",
            "字幕与样式",
            "切换线路 / 换源",
            "弹幕设置"
        };
        Runnable[] viewActions = {
            () -> controls.tracks(1),
            () -> controls.subtitleQuickMenu(),
            () -> controls.chooseLine(),
            () -> controls.danmaku()
        };
        for (int i = 0; i < viewLabels.length; i++) {
            final Runnable act = viewActions[i];
            Button b = buildQuickSideRow(a, drawer, viewLabels[i], "quick-side-v-" + i, act);
            if (firstBtn[0] == null) firstBtn[0] = b;
            allBtns.add(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, a.dp(44));
            lp.bottomMargin = a.dp(8);
            list.addView(b, lp);
        }

        TextView sec2 = a.text("内核与排障工具", 14, MainActivity.MUTED);
        sec2.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams sec2Lp = new LinearLayout.LayoutParams(-1, -2);
        sec2Lp.topMargin = a.dp(8);
        sec2Lp.bottomMargin = a.dp(8);
        list.addView(sec2, sec2Lp);

        String[] toolLabels = {
            "播放内核 · " + engLabel,
            "播放信息与诊断",
            "扫码导出运行日志",
            "更多播放设置"
        };
        Runnable[] toolActions = {
            () -> controls.engine(),
            () ->
                    controls.message(
                            a.player == null
                                    ? "播放器尚未准备好。"
                                    : a.player.playbackInfo()
                                            + "\n"
                                            + (controls.surface != null
                                                    ? controls.surface.outputName()
                                                    : "")),
            () -> CrashReportDialog.showRuntimeLogQrDialog(a),
            () -> controls.more()
        };
        for (int i = 0; i < toolLabels.length; i++) {
            final Runnable act = toolActions[i];
            Button b = buildQuickSideRow(a, drawer, toolLabels[i], "quick-side-t-" + i, act);
            allBtns.add(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, a.dp(44));
            lp.bottomMargin = a.dp(8);
            list.addView(b, lp);
        }

        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        FrameLayout.LayoutParams sheetLp =
                new FrameLayout.LayoutParams(
                        a.dp(320),
                        WindowManager.LayoutParams.MATCH_PARENT,
                        Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        sheetLp.setMargins(0, a.dp(20), a.dp(20), a.dp(20));
        root.addView(sheet, sheetLp);

        controls.dialogOpen = true;
        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, drawer, null, null);
        drawer.setOnDismissListener(
                d -> {
                    controls.dialogOpen = false;
                    TvDialogFocusCoordinator.onDismiss(a, drawer, focusToken, false);
                });
        drawer.setContentView(root, new ViewGroup.LayoutParams(a.windowWidth(), a.windowHeight()));
        drawer.show();
        if (drawer.getWindow() != null) {
            drawer.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }
        TvDialogFocusCoordinator.ensureDialogInitialFocus(drawer, firstBtn[0]);
    }

    private static Button buildQuickSideRow(
            final MainActivity a,
            final Dialog drawer,
            String label,
            String tag,
            final Runnable action) {
        final Button item =
                a.button(
                        label,
                        tag,
                        () -> {
                            drawer.dismiss();
                            if (action != null && a.ui != null) {
                                a.ui.post(action);
                            }
                        });
        item.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        item.setTextSize(14);
        item.setMinHeight(a.dp(44));
        item.setMinimumHeight(a.dp(44));
        item.setPadding(a.dp(14), 0, a.dp(14), 0);
        item.setSingleLine(true);
        item.setEllipsize(TextUtils.TruncateAt.END);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(12));
        bg.setColor(0xFF1A1D24);
        bg.setStroke(Math.max(1, a.dp(0.8f)), 0x24FFFFFF);
        item.setBackground(bg);
        item.setTextColor(0xFFD0D7E2);
        item.setOnFocusChangeListener(
                (v, focused) -> {
                    bg.setColor(focused ? 0xFF2A303C : 0xFF1A1D24);
                    bg.setStroke(
                            Math.max(1, a.dp(focused ? 1.5f : 0.8f)),
                            focused ? 0xFFE6E8EC : 0x24FFFFFF);
                    item.setTextColor(focused ? 0xFFE6E8EC : 0xFFD0D7E2);
                    item.setScaleX(focused ? 1.02f : 1f);
                    item.setScaleY(focused ? 1.02f : 1f);
                });
        item.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN
                            && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        drawer.dismiss();
                        return true;
                    }
                    return false;
                });
        return item;
    }

    static void showSubtitleStyleDrawer(
            MainActivity a, int selectedIndex, PlayerBubble.IntAction onSelect) {
        
        final Dialog drawer = new TvRemoteDialog(a);
        drawer.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (drawer.getWindow() != null) {
            drawer.getWindow().getDecorView().setTag("app-dialog");
            drawer.getWindow()
                    .setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            drawer.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            drawer.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(0x55000000);
        root.setOnClickListener(v -> drawer.dismiss());

        LinearLayout sheet = a.vertical();
        sheet.setPadding(a.dp(22), a.dp(24), a.dp(22), a.dp(24));
        android.graphics.drawable.GradientDrawable bg = a.bg(0xf2151d1a, 24);
        bg.setStroke(a.dp(1), 0x38ffffff);
        sheet.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));
        sheet.setClickable(true);

        TextView head = a.text("字幕颜色与样式（抽屉菜单）", 18, MainActivity.WHITE);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        sheet.addView(head);
        a.gap(sheet, 4);
        sheet.addView(a.text("上下移动实时预览，按确认键完成选择", 14, MainActivity.MUTED));
        a.gap(sheet, 14);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = a.vertical();
        Button initialFocus = null;
        for (int i = 0; i < SubtitleOverlayView.STYLE_LABELS.length; i++) {
            final int idx = i;
            String label =
                    (i == selectedIndex ? "✓  " : "    ") + SubtitleOverlayView.STYLE_LABELS[i];
            Button item =
                    a.button(
                            label,
                            "sub-style-" + i,
                            () -> {
                                onSelect.accept(idx);
                                drawer.dismiss();
                            });
            item.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            item.setTextSize(14);
            item.setMinHeight(a.dp(44));
            item.setMinimumHeight(a.dp(44));
            item.setTextColor(SubtitleOverlayView.STYLE_COLORS[i]);
            item.setOnFocusChangeListener(
                    (v, focused) -> {
                        FocusMotion.style(
                                a,
                                item,
                                focused,
                                0xff1a1d24,
                                0xff2a303c,
                                14,
                                SubtitleOverlayView.STYLE_COLORS[idx],
                                0xffe6e8ec,
                                false,
                                1.02f);
                        if (focused) {
                            onSelect.accept(idx);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, a.dp(44));
            lp.bottomMargin = a.dp(8);
            list.addView(item, lp);
            if (i == selectedIndex) initialFocus = item;
        }
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        FrameLayout.LayoutParams sheetLp =
                new FrameLayout.LayoutParams(
                        a.dp(360),
                        WindowManager.LayoutParams.MATCH_PARENT,
                        Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        sheetLp.setMargins(0, a.dp(20), a.dp(20), a.dp(20));
        root.addView(sheet, sheetLp);
        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, drawer, null, null);
        drawer.setOnDismissListener(
                d -> TvDialogFocusCoordinator.onDismiss(a, drawer, focusToken, false));
        drawer.setContentView(root, new ViewGroup.LayoutParams(a.windowWidth(), a.windowHeight()));
        drawer.show();
        if (drawer.getWindow() != null) {
            drawer.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }
        TvDialogFocusCoordinator.ensureDialogInitialFocus(drawer, initialFocus);
    }

    static void showSubtitleAdjuster(
            MainActivity a, SubtitleOverlayView liveSub, Runnable onChanged) {
        final Dialog dlg = new TvRemoteDialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().getDecorView().setTag("app-dialog");
            dlg.getWindow()
                    .setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dlg.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }
        if (liveSub != null) {
            liveSub.setVisibility(View.INVISIBLE);
            if (a.controlsVisible) a.showControls(false);
        }

        FrameLayout fullRoot = new FrameLayout(a);
        if (liveSub == null) {
            fullRoot.setBackgroundColor(0xee080e0c);
        } else {
            fullRoot.setBackgroundColor(0x28000000);
        }

        final SubtitleOverlayView previewCanvas = new SubtitleOverlayView(a);
        previewCanvas.setPreviewActive(true);
        previewCanvas.setShowAxisGuides(true);
        fullRoot.addView(previewCanvas, new FrameLayout.LayoutParams(-1, -1));

        final SeekBar[] sizeBarRef = new SeekBar[1];
        final SeekBar[] weightBarRef = new SeekBar[1];
        final TextView[] sizeValRef = new TextView[1];
        final TextView[] weightValRef = new TextView[1];
        final TextView[] posValRef = new TextView[1];
        final TextView[] styleBtnTextRef = new TextView[1];
        final View[] initialTvFocusRef = new View[1];
        final boolean[] internalSync = {false};
        final int savedScrollY = a.scroll != null ? a.scroll.getScrollY() : 0;
        final String savedFocusTag =
                a.getCurrentFocus() != null && a.getCurrentFocus().getTag() instanceof String
                        ? (String) a.getCurrentFocus().getTag()
                        : (a.current != null ? a.current.focus : null);
        final int savedDescendantFocus =
                a.scroll != null
                        ? a.scroll.getDescendantFocusability()
                        : ViewGroup.FOCUS_AFTER_DESCENDANTS;
        if (a.scroll != null && liveSub == null) {
            a.scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        final Runnable syncState =
                () -> {
                    int sz = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
                    int bt = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
                    int st = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
                    int wt = Prefs.clampSubtitleWeight(a.prefs.getInt(Prefs.SUBTITLE_WEIGHT, 50));
                    int ox = Prefs.clampSubtitleOffsetX(a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0));

                    previewCanvas.applyStylePreset(st, wt);
                    previewCanvas.setSubtitleSizeValue(sz);
                    previewCanvas.setSubtitleBottomDp(bt);
                    previewCanvas.setHorizontalOffsetPercent(ox);

                    internalSync[0] = true;
                    if (sizeBarRef[0] != null) sizeBarRef[0].setProgress(sz - 25);
                    if (weightBarRef[0] != null) weightBarRef[0].setProgress(wt);
                    internalSync[0] = false;

                    if (sizeValRef[0] != null) sizeValRef[0].setText(sz + "");
                    if (weightValRef[0] != null) weightValRef[0].setText(wt + "");
                    if (posValRef[0] != null) {
                        posValRef[0].setText(
                                "高度 "
                                        + bt
                                        + "dp · "
                                        + (Math.abs(ox) <= 2
                                                ? "中轴线居中 ✓"
                                                : ("水平 " + (ox > 0 ? "+" : "") + ox)));
                    }
                    if (styleBtnTextRef[0] != null) {
                        styleBtnTextRef[0].setText(
                                "字幕颜色与样式  ·  " + SubtitleOverlayView.STYLE_LABELS[st] + "  ▸");
                        styleBtnTextRef[0].setTextColor(SubtitleOverlayView.STYLE_COLORS[st]);
                    }
                    if (liveSub != null && onChanged != null) onChanged.run();
                };

        final Runnable resetDefaults =
                () -> {
                    a.prefs
                            .edit()
                            .putInt(Prefs.SUBTITLE_SIZE, 45)
                            .putInt(Prefs.SUBTITLE_BOTTOM, 24)
                            .putInt(Prefs.SUBTITLE_WEIGHT, 50)
                            .putInt(Prefs.SUBTITLE_OFFSET_X, 0)
                            .putInt(Prefs.SUBTITLE_STYLE, 0)
                            .apply();
                    syncState.run();
                };

        {
            // =================================================================
            // TV FULL-SCREEN SUBTITLE PREVIEW & ADJUSTER
            // - D-Pad 2D position adjustment with center-axis guide lines
            // - Dedicated SeekBar slider for Subtitle Size (字幕大小)
            // - Dedicated SeekBar slider for Subtitle Weight (字体粗细)
            // - Slide-in Drawer Menu for Subtitle Color & Style (字幕颜色与样式)
            // =================================================================
            LinearLayout tvPanel = a.vertical();
            tvPanel.setPadding(a.dp(22), a.dp(16), a.dp(22), a.dp(16));
            android.graphics.drawable.GradientDrawable bg = a.bg(0xe4141c19, 22);
            bg.setStroke(a.dp(1), 0x40ffffff);
            tvPanel.setBackground(
                    TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));

            LinearLayout headerRow = a.row();
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = a.text("全屏字幕实时预览与调节", 17, MainActivity.WHITE);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            headerRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView posStatus = a.text("", 14f, 0xFFE6E8EC);
            posValRef[0] = posStatus;
            headerRow.addView(posStatus);
            tvPanel.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));
            a.gap(tvPanel, 10);

            // 1. D-Pad Position Control Row (Interactive 2D D-Pad Mode + Quick Step Buttons)
            final boolean[] posDpadActive = {false};
            LinearLayout posRow = a.row();
            posRow.setGravity(Gravity.CENTER_VERTICAL);
            final Button posDpadBtn = a.button("十字方向键调位置（点击进入全向微调）", "tv-sub-pos-mode", () -> {});
            posDpadBtn.setId(View.generateViewId());
            posDpadBtn.setNextFocusUpId(posDpadBtn.getId());
            posDpadBtn.setNextFocusLeftId(posDpadBtn.getId());
            posDpadBtn.setTextSize(13f);
            posDpadBtn.setMinHeight(a.dp(40));
            posDpadBtn.setMinimumHeight(a.dp(40));
            initialTvFocusRef[0] = posDpadBtn;

            final Runnable updatePosModeUi =
                    () -> {
                        boolean active = posDpadActive[0];
                        posDpadBtn.setText(
                                active ? "● 正在用 ▲▼◀▶ 调节位置（按确认键或返回键退出位置模式）" : "十字方向键调位置（点击进入全向微调）");
                        int selfId = posDpadBtn.getId();
                        posDpadBtn.setNextFocusUpId(selfId);
                        posDpadBtn.setNextFocusLeftId(selfId);
                        posDpadBtn.setNextFocusDownId(active ? selfId : View.NO_ID);
                        posDpadBtn.setNextFocusRightId(active ? selfId : View.NO_ID);
                    };

            posDpadBtn.setOnClickListener(
                    v -> {
                        posDpadActive[0] = !posDpadActive[0];
                        updatePosModeUi.run();
                        posDpadBtn.requestFocus();
                    });

            final View.OnKeyListener posModeKeyHandler =
                    (v, keyCode, event) -> {
                        if (!posDpadActive[0]) {
                            return false;
                        }
                        int action = event.getAction();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            if (action == KeyEvent.ACTION_DOWN) {
                                int bt =
                                        Prefs.clampSubtitleBottom(
                                                a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24) + 4);
                                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply();
                                syncState.run();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (action == KeyEvent.ACTION_DOWN) {
                                int bt =
                                        Prefs.clampSubtitleBottom(
                                                a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24) - 4);
                                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply();
                                syncState.run();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (action == KeyEvent.ACTION_DOWN) {
                                int ox =
                                        Prefs.clampSubtitleOffsetX(
                                                a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0) - 4);
                                if (Math.abs(ox) <= 2) ox = 0;
                                a.prefs.edit().putInt(Prefs.SUBTITLE_OFFSET_X, ox).apply();
                                syncState.run();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (action == KeyEvent.ACTION_DOWN) {
                                int ox =
                                        Prefs.clampSubtitleOffsetX(
                                                a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0) + 4);
                                if (Math.abs(ox) <= 2) ox = 0;
                                a.prefs.edit().putInt(Prefs.SUBTITLE_OFFSET_X, ox).apply();
                                syncState.run();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_BACK
                                || keyCode == KeyEvent.KEYCODE_ESCAPE
                                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            if (action == KeyEvent.ACTION_UP) {
                                posDpadActive[0] = false;
                                updatePosModeUi.run();
                                posDpadBtn.requestFocus();
                            }
                            return true;
                        }
                        return true;
                    };

            posDpadBtn.setOnKeyListener(posModeKeyHandler);
            dlg.setOnKeyListener(
                    (d, keyCode, event) -> posModeKeyHandler.onKey(posDpadBtn, keyCode, event));
            LinearLayout.LayoutParams posBtnLp = new LinearLayout.LayoutParams(0, a.dp(40), 1f);
            posBtnLp.rightMargin = a.dp(8);
            posRow.addView(posDpadBtn, posBtnLp);

            Button upBtn =
                    a.button(
                            "▲ 上移",
                            "tv-sub-up",
                            () -> {
                                int bt =
                                        Prefs.clampSubtitleBottom(
                                                a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24) + 6);
                                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply();
                                syncState.run();
                            });
            upBtn.setId(View.generateViewId());
            upBtn.setNextFocusUpId(upBtn.getId());
            upBtn.setTextSize(12.5f);
            upBtn.setMinHeight(a.dp(40));
            upBtn.setMinimumHeight(a.dp(40));
            LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(-2, a.dp(40));
            upLp.rightMargin = a.dp(6);
            posRow.addView(upBtn, upLp);

            Button downBtn =
                    a.button(
                            "▼ 下移",
                            "tv-sub-down",
                            () -> {
                                int bt =
                                        Prefs.clampSubtitleBottom(
                                                a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24) - 6);
                                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply();
                                syncState.run();
                            });
            downBtn.setId(View.generateViewId());
            downBtn.setNextFocusUpId(downBtn.getId());
            downBtn.setNextFocusRightId(downBtn.getId());
            downBtn.setTextSize(12.5f);
            downBtn.setMinHeight(a.dp(40));
            downBtn.setMinimumHeight(a.dp(40));
            posRow.addView(downBtn, new LinearLayout.LayoutParams(-2, a.dp(40)));
            tvPanel.addView(posRow, new LinearLayout.LayoutParams(-1, -2));

            a.gap(tvPanel, 8);

            // 2. Dedicated SeekBar Slider for Subtitle Size (字幕大小)
            LinearLayout sizeRow = a.row();
            sizeRow.setGravity(Gravity.CENTER_VERTICAL);
            sizeRow.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
            sizeRow.setBackground(a.bg(0x1fffffff, 12));
            TextView sizeLbl = a.text("字幕大小（◀ ▶ 滑动）", 14f, MainActivity.WHITE);
            sizeRow.addView(sizeLbl, new LinearLayout.LayoutParams(a.dp(150), -2));
            final SeekBar tvSizeBar = new SeekBar(a);
            tvSizeBar.setMax(40);
            tvSizeBar.setKeyProgressIncrement(2);
            UiCompat.setDefaultFocusHighlightEnabled(tvSizeBar, false);
            tvSizeBar.setFocusable(true);
            UiCompat.tintSeekBar(tvSizeBar, 0xFF0A84FF, Color.WHITE);
            tvSizeBar.setOnFocusChangeListener(
                    (v, f) ->
                            FocusMotion.style(
                                    a,
                                    sizeRow,
                                    f,
                                    0x1fffffff,
                                    0x330A84FF,
                                    12,
                                    MainActivity.WHITE,
                                    MainActivity.WHITE,
                                    false,
                                    1.01f));
            sizeBarRef[0] = tvSizeBar;
            sizeRow.addView(tvSizeBar, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView tvSizeVal = a.text("45", 14f, 0xFFE6E8EC);
            tvSizeVal.setGravity(Gravity.RIGHT);
            sizeValRef[0] = tvSizeVal;
            sizeRow.addView(tvSizeVal, new LinearLayout.LayoutParams(a.dp(40), -2));
            tvPanel.addView(sizeRow, new LinearLayout.LayoutParams(-1, -2));

            a.gap(tvPanel, 8);

            // 3. Dedicated SeekBar Slider for Subtitle Weight / Thickness (字体粗细)
            LinearLayout weightRow = a.row();
            weightRow.setGravity(Gravity.CENTER_VERTICAL);
            weightRow.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
            weightRow.setBackground(a.bg(0x1fffffff, 12));
            TextView weightLbl = a.text("字体粗细（◀ ▶ 滑动）", 14f, MainActivity.WHITE);
            weightRow.addView(weightLbl, new LinearLayout.LayoutParams(a.dp(150), -2));
            final SeekBar tvWeightBar = new SeekBar(a);
            tvWeightBar.setMax(100);
            tvWeightBar.setKeyProgressIncrement(5);
            UiCompat.setDefaultFocusHighlightEnabled(tvWeightBar, false);
            tvWeightBar.setFocusable(true);
            UiCompat.tintSeekBar(tvWeightBar, 0xff5ac8fa, Color.WHITE);
            tvWeightBar.setOnFocusChangeListener(
                    (v, f) ->
                            FocusMotion.style(
                                    a,
                                    weightRow,
                                    f,
                                    0x1fffffff,
                                    0x385ac8fa,
                                    12,
                                    MainActivity.WHITE,
                                    MainActivity.WHITE,
                                    false,
                                    1.01f));
            weightBarRef[0] = tvWeightBar;
            weightRow.addView(tvWeightBar, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView tvWeightVal = a.text("50", 14f, 0xFFE6E8EC);
            tvWeightVal.setGravity(Gravity.RIGHT);
            weightValRef[0] = tvWeightVal;
            weightRow.addView(tvWeightVal, new LinearLayout.LayoutParams(a.dp(40), -2));
            tvPanel.addView(weightRow, new LinearLayout.LayoutParams(-1, -2));

            tvSizeBar.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                        @Override
                        public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                            if (internalSync[0]) return;
                            a.prefs.edit().putInt(Prefs.SUBTITLE_SIZE, 25 + p).apply();
                            syncState.run();
                        }

                        @Override
                        public void onStartTrackingTouch(SeekBar b) {}

                        @Override
                        public void onStopTrackingTouch(SeekBar b) {}
                    });
            tvWeightBar.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                        @Override
                        public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                            if (internalSync[0]) return;
                            a.prefs.edit().putInt(Prefs.SUBTITLE_WEIGHT, p).apply();
                            syncState.run();
                        }

                        @Override
                        public void onStartTrackingTouch(SeekBar b) {}

                        @Override
                        public void onStopTrackingTouch(SeekBar b) {}
                    });

            a.gap(tvPanel, 8);

            // 4. Drawer Menu Button for Subtitle Color & Style + Reset & Done Buttons
            LinearLayout bottomRow = a.row();
            bottomRow.setGravity(Gravity.CENTER_VERTICAL);
            Button styleDrawerBtn =
                    a.button(
                            "字幕颜色与样式",
                            "tv-sub-style-drawer",
                            () -> {
                                int curSt =
                                        Prefs.clampSubtitleStyle(
                                                a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
                                showSubtitleStyleDrawer(
                                        a,
                                        curSt,
                                        idx -> {
                                            a.prefs
                                                    .edit()
                                                    .putInt(Prefs.SUBTITLE_STYLE, idx)
                                                    .apply();
                                            syncState.run();
                                        });
                            });
            styleDrawerBtn.setId(View.generateViewId());
            styleDrawerBtn.setNextFocusDownId(styleDrawerBtn.getId());
            styleDrawerBtn.setNextFocusLeftId(styleDrawerBtn.getId());
            styleDrawerBtn.setTextSize(13f);
            styleDrawerBtn.setMinHeight(a.dp(42));
            styleDrawerBtn.setMinimumHeight(a.dp(42));
            styleBtnTextRef[0] = styleDrawerBtn;
            LinearLayout.LayoutParams styleLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
            styleLp.rightMargin = a.dp(8);
            bottomRow.addView(styleDrawerBtn, styleLp);

            Button resetBtn = a.button("恢复默认", "tv-sub-reset", resetDefaults);
            resetBtn.setId(View.generateViewId());
            resetBtn.setNextFocusDownId(resetBtn.getId());
            resetBtn.setTextSize(13f);
            resetBtn.setMinHeight(a.dp(42));
            resetBtn.setMinimumHeight(a.dp(42));
            LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, a.dp(42));
            resetLp.rightMargin = a.dp(8);
            bottomRow.addView(resetBtn, resetLp);

            Button doneBtn = a.button("完成", "tv-sub-done", dlg::dismiss);
            doneBtn.setId(View.generateViewId());
            doneBtn.setNextFocusDownId(doneBtn.getId());
            doneBtn.setNextFocusRightId(doneBtn.getId());
            doneBtn.setTextSize(13f);
            doneBtn.setMinHeight(a.dp(42));
            doneBtn.setMinimumHeight(a.dp(42));
            bottomRow.addView(doneBtn, new LinearLayout.LayoutParams(-2, a.dp(42)));
            tvPanel.addView(bottomRow, new LinearLayout.LayoutParams(-1, -2));

            FrameLayout.LayoutParams panelLp =
                    new FrameLayout.LayoutParams(
                            Math.min(a.windowWidth() - a.dp(48), a.dp(660)),
                            -2,
                            Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            panelLp.topMargin = a.dp(24);
            fullRoot.addView(tvPanel, panelLp);
        }

        syncState.run();

        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, savedFocusTag);
        dlg.setOnDismissListener(
                d -> {
                    if (a.scroll != null && liveSub == null) {
                        a.scroll.setDescendantFocusability(savedDescendantFocus);
                        a.scroll.scrollTo(0, savedScrollY);
                    }
                    if (a.current != null && liveSub == null) {
                        if (savedFocusTag != null) a.current.focus = savedFocusTag;
                        a.current.scroll = savedScrollY;
                    }
                    if (liveSub != null) {
                        liveSub.setPreviewActive(false);
                        liveSub.setVisibility(View.VISIBLE);
                    }
                    if (onChanged != null) onChanged.run();
                    TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, liveSub != null);
                });
        dlg.setContentView(fullRoot, new ViewGroup.LayoutParams(a.windowWidth(), a.windowHeight()));
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow()
                    .setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT);
        }
        if (initialTvFocusRef[0] != null) {
            initialTvFocusRef[0].requestFocus();
            initialTvFocusRef[0].post(initialTvFocusRef[0]::requestFocus);
        }
    }

    static int getVideoIntro(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a == null) return 0;
        String siteKey = site == null ? "" : site.key;
        String videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode);
        if (a.privateMode) {
            return VideoSkipStore.getPrivateSkip(siteKey, videoId, true);
        }
        if (a.prefs == null) return 0;
        return VideoSkipStore.readIntro(
                a.prefs.getString(Prefs.VIDEO_SKIP_RECORDS, "[]"), siteKey, videoId);
    }

    static int getVideoOutro(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a == null) return 0;
        String siteKey = site == null ? "" : site.key;
        String videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode);
        if (a.privateMode) {
            return VideoSkipStore.getPrivateSkip(siteKey, videoId, false);
        }
        if (a.prefs == null) return 0;
        return VideoSkipStore.readOutro(
                a.prefs.getString(Prefs.VIDEO_SKIP_RECORDS, "[]"), siteKey, videoId);
    }

    static void setVideoSkip(
            MainActivity a, Cms.Site site, Cms.Video video, boolean intro, int seconds) {
        if (a == null) return;
        if (a.isTvDevice() && !a.privateMode && VideoMarkerRepository.clearing()) {
            a.toast("正在保存清除结果，请稍候");
            return;
        }
        String siteKey = site == null ? "" : site.key;
        String videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode);
        if (a.privateMode) {
            VideoSkipStore.setPrivateSkip(siteKey, videoId, intro, seconds);
            return;
        }
        if (a.prefs == null) return;
        String updated =
                VideoSkipStore.writeSkip(
                        a.prefs.getString(Prefs.VIDEO_SKIP_RECORDS, "[]"),
                        siteKey,
                        videoId,
                        intro,
                        seconds,
                        System.currentTimeMillis());
        a.prefs.edit().putString(Prefs.VIDEO_SKIP_RECORDS, updated).apply();
    }

    static int countVideoSkipRecords(MainActivity a) {
        if (a == null) return 0;
        if (a.privateMode) return VideoSkipStore.countPrivateRecords();
        if (a.prefs == null) return 0;
        return VideoSkipStore.countRecords(a.prefs.getString(Prefs.VIDEO_SKIP_RECORDS, "[]"));
    }

    static void clearVideoSkipRecords(MainActivity a, Runnable onChanged) {
        if (a == null || a.switchingPrivacy || a.isDestroyed()) return;
        
        if (VideoMarkerRepository.clearing()) {
            a.toast("正在保存清除结果，请稍候");
            return;
        }
        if (a.markerHost != null) a.markerHost.abort();
        if (a.playbackControls != null) a.playbackControls.resetMarkers();
        if (a.privateMode) {
            VideoMarkerRepository.clearPrivate();
            VideoSkipStore.clearPrivateRecords();
            a.toast("已清除当前空间的片头片尾记录");
            if (onChanged != null) onChanged.run();
            return;
        }
        final android.content.SharedPreferences capturedPrefs = a.prefs;
        if (capturedPrefs == null) return;
        final int generation = a.generation;
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final MarkerClearTask.Write clear =
                VideoMarkerRepository.preparePublicClear(a.getFilesDir());
        if (clear == null) return;
        a.toast("正在清除当前空间的记录");
        try {
            MarkerClearTask.submit(
                    clear,
                    () -> MarkerLegacyCommit.clear(capturedPrefs),
                    (newer, failure) -> {
                        // Release even if the old Activity is destroyed and its UI queue is
                        // discarded.
                        VideoMarkerRepository.finishClear();
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || a.isDestroyed()
                                            || a.switchingPrivacy
                                            || a.generation != generation
                                            || a.prefs != capturedPrefs
                                            || !context.matches(
                                                    a.config, a.privateMode, a.engineEpoch)) return;
                                    if (a.playbackControls != null)
                                        a.playbackControls.resetMarkers();
                                    if (failure != null) {
                                        a.notice(
                                                newer
                                                        ? "新标记已清空，旧记录写盘未确认，请重新检查"
                                                        : "新标记清除未确认，旧记录保留：" + failure.getMessage());
                                        return;
                                    }
                                    a.toast("已清除当前空间的片头片尾记录");
                                    if (onChanged != null) onChanged.run();
                                });
                    });
        } catch (RuntimeException rejected) {
            VideoMarkerRepository.finishClear();
            a.notice("清除任务未启动，原记录保留");
        }
    }

    static void showSkipAdjuster(
            MainActivity a,
            boolean intro,
            int currentPlayerPosMs,
            int currentPlayerDurMs,
            Runnable onChanged) {
        showVideoSkipRecordsDialog(a, onChanged);
    }

    static void showVideoSkipRecordsDialog(MainActivity a, Runnable onChanged) {
        if (a == null) return;
        int count = countVideoSkipRecords(a);
        int v2Count = a.isTvDevice() ? VideoMarkerRepository.count(a) : 0;
        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("片头片尾独立记录")
                        .setMessage(
                                a.isTvDevice()
                                        ? "旧记录为片头持续秒数/片尾剩余秒数；新标记为本集本线路绝对毫秒节点，互不改写。\n旧记录："
                                                + count
                                                + "，新标记："
                                                + (v2Count < 0 ? "读取失败，原文件保留" : v2Count)
                                                + "。\n清空将删除本空间两代记录及当前会话标记；不影响另一空间或远端。"
                                        : "每部影片在播放页面点击「片头」或「片尾」按钮时，会优先默认记录当前播放时间，并支持按秒微调。\n\n"
                                                + "记录仅对当前影片独立生效，不会全局同步影响其他影视。\n"
                                                + "当前本机已保存："
                                                + count
                                                + " 部影片记录。")
                        .setNegativeButton("关闭", null);
        if (count > 0 || a.isTvDevice()) {
            b.setPositiveButton(
                    "清空全部记录",
                    (d, w) -> {
                        clearVideoSkipRecords(a, onChanged);
                    });
        }
        b.show();
    }

    static void showSkipAdjuster(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            boolean intro,
            int currentPlayerPosMs,
            int currentPlayerDurMs,
            Runnable onChanged) {
        if (site == null || video == null) {
            showVideoSkipRecordsDialog(a, onChanged);
            return;
        }
        final int savedSec = intro ? getVideoIntro(a, site, video) : getVideoOutro(a, site, video);
        final int captureSec =
                PlaybackControls.captureSkipSecondsFromPlayback(intro, currentPlayerPosMs, currentPlayerDurMs);
        final boolean hasCapture = captureSec > 0;
        final boolean tv = a.isTvDevice();
        final int cardWidth =
                PlaybackControls.resolveSkipDialogWidthPx(a.windowWidth(), a.dp(tv ? 452 : 368), a.dp(tv ? 96 : 36));

        final Dialog dlg = new TvRemoteDialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final PlaybackControls owner = a.playbackControls;
        if (owner != null) {
            if (owner.activeDialog != null) owner.activeDialog.dismiss();
            owner.activeDialog = dlg;
            owner.dialogOpen = true;
            owner.hideButtonTooltip(true);
            if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        }

        LinearLayout card = a.vertical();
        card.setTag("skip-adjuster-card");
        card.setClipChildren(true);
        card.setClipToPadding(true);
        card.setPadding(a.dp(20), a.dp(16), a.dp(20), a.dp(16));
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0xf723252d, 0xfa15161c});
        bg.setCornerRadius(a.dp(20));
        bg.setStroke(Math.max(1, a.dp(0.9f)), 0x36ffffff);
        card.setBackground(
                a.isTvDevice()
                        ? TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a))
                        : bg);

        // Header row: compact title + live time readout
        LinearLayout headRow = a.row();
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = a.text(intro ? "片头时间编辑" : "片尾时间编辑", 16f, MainActivity.WHITE);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setSingleLine(true);
        headRow.addView(title);
        TextView scope = a.text("  · 本剧通用", 14f, MainActivity.MUTED);
        scope.setSingleLine(true);
        headRow.addView(scope, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView valueLabel = a.text("", 15.5f, 0xFFE6E8EC);
        valueLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        valueLabel.setSingleLine(true);
        valueLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        headRow.addView(valueLabel, new LinearLayout.LayoutParams(-2, -2));
        card.addView(headRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 4);

        TextView sub =
                a.text(
                        tv
                                ? (intro
                                        ? "本剧各集自动延续 · 单击片头键设为当前时间，双击打开此面板微调"
                                        : "本剧各集自动延续 · 单击片尾键设为当前位置，双击打开此面板微调")
                                : "本剧各集自动延续，不全局影响其他影视",
                        11.5f,
                        0xa8ebebf5);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(sub, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 12);

        // Compact SeekBar row with min/max labels
        LinearLayout barRow = a.row();
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView minTv = a.text("00:00", 14f, MainActivity.MUTED);
        minTv.setSingleLine(true);
        barRow.addView(minTv, new LinearLayout.LayoutParams(-2, -2));

        final SeekBar bar = new SeekBar(a);
        bar.setId(View.generateViewId());
        bar.setMax(VideoSkipStore.MAX_SKIP_SECONDS);
        bar.setKeyProgressIncrement(5);
        UiCompat.tintSeekBar(bar, 0xFF0A84FF, Color.WHITE);
        UiCompat.setDefaultFocusHighlightEnabled(bar, false);
        bar.setProgress(savedSec);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, a.dp(30), 1f);
        barLp.leftMargin = a.dp(8);
        barLp.rightMargin = a.dp(8);
        barRow.addView(bar, barLp);

        TextView maxTv =
                a.text(
                        PlaybackController.formatTime(VideoSkipStore.MAX_SKIP_SECONDS * 1000),
                        11f,
                        MainActivity.MUTED);
        maxTv.setSingleLine(true);
        barRow.addView(maxTv, new LinearLayout.LayoutParams(-2, -2));
        card.addView(barRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 12);

        final int[] currentSecRef = {savedSec};
        final boolean[] mutatedRef = {false};
        final PlayerBubble.IntAction renderSec =
                sec -> {
                    int clamped = VideoSkipStore.clampSkipSeconds(sec);
                    currentSecRef[0] = clamped;
                    if (bar.getProgress() != clamped) bar.setProgress(clamped);
                    if (clamped <= 0) {
                        valueLabel.setText("未设置");
                        valueLabel.setTextColor(MainActivity.MUTED);
                    } else {
                        String fmt = PlaybackController.formatTime(clamped * 1000);
                        valueLabel.setText(intro ? fmt : "结束前 " + fmt);
                        valueLabel.setTextColor(0xFFE6E8EC);
                    }
                };
        final PlayerBubble.IntAction commitSec =
                sec -> {
                    int clamped = VideoSkipStore.clampSkipSeconds(sec);
                    mutatedRef[0] = true;
                    setVideoSkip(a, site, video, intro, clamped);
                    if (a.isTvDevice() && owner != null && !a.isLive() && !a.isCast()) {
                        owner.markers().inheritLegacy(intro);
                    }
                    if (!intro && a.player != null && !"live".equals(site.key)) {
                        if (a.isTvDevice() && owner != null) owner.refreshMarkerPlaybackMode();
                        else
                            a.player.setRepeatOne(
                                    PlaybackControls.shouldEnableNativeRepeatOne(
                                            a.prefs.getInt(Prefs.REPEAT_MODE, 0), clamped == 0));
                    }
                    renderSec.accept(clamped);
                };
        renderSec.accept(savedSec);

        // Row 1: 6 equal-weight step buttons (mathematically guaranteed zero overflow)
        final int[] deltas = {-15, -5, -1, 1, 5, 15};
        final String[] stepLabels = {"-15s", "-5s", "-1s", "+1s", "+5s", "+15s"};
        LinearLayout stepRow = a.row();
        stepRow.setTag("skip-step-row");
        stepRow.setWeightSum(deltas.length);
        stepRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView[] stepBtns = new TextView[deltas.length];
        for (int i = 0; i < deltas.length; i++) {
            final int delta = deltas[i];
            final TextView b = a.text(stepLabels[i], 14f, MainActivity.WHITE);
            b.setId(View.generateViewId());
            b.setTag("skip-step:" + delta);
            b.setTypeface(null, android.graphics.Typeface.BOLD);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(0, 0, 0, 0);
            b.setFocusable(true);
            b.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            styleSkipDialogPill(a, b, false, 0x22ffffff, MainActivity.WHITE);
            b.setOnFocusChangeListener(
                    (v, f) -> styleSkipDialogPill(a, b, f, 0x22ffffff, MainActivity.WHITE));
            b.setOnClickListener(v -> commitSec.accept(currentSecRef[0] + delta));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, a.dp(36), 1f);
            if (i + 1 < deltas.length) lp.rightMargin = a.dp(5);
            stepRow.addView(b, lp);
            stepBtns[i] = b;
        }
        card.addView(stepRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 10);

        // Row 2: 3 equal-weight action buttons (设为当前 / 清除 / 完成) — zero overflow
        LinearLayout actionRow = a.row();
        actionRow.setTag("skip-action-row");
        actionRow.setWeightSum(3f);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);

        String captureLabel =
                hasCapture
                        ? ("设为当前 " + PlaybackController.formatTime(captureSec * 1000))
                        : "设为当前时间";
        final TextView captureBtn =
                makeSkipDialogAction(
                        a,
                        captureLabel,
                        "skip-confirm-current",
                        0x2AFFFFFF,
                        0xFFE8ECF2,
                        () -> {
                            if (captureSec > 0) {
                                commitSec.accept(captureSec);
                            } else if (captureSec < 0) {
                                a.toast("当前距片尾超过 20 分钟，请使用上方按键微调");
                            } else {
                                a.toast("播放尚未就绪，请先播放后再记录当前时间");
                            }
                        });
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        capLp.rightMargin = a.dp(8);
        actionRow.addView(captureBtn, capLp);

        final TextView clearBtn =
                makeSkipDialogAction(
                        a, "清除本片", "skip-clear", 0x24ffffff, 0xe6f5f5f7, () -> commitSec.accept(0));
        LinearLayout.LayoutParams clrLp = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        clrLp.rightMargin = a.dp(8);
        actionRow.addView(clearBtn, clrLp);

        final TextView doneBtn =
                makeSkipDialogAction(
                        a, "完成", "skip-done", 0xff1e7b52, MainActivity.WHITE, dlg::dismiss);
        actionRow.addView(doneBtn, new LinearLayout.LayoutParams(0, a.dp(38), 1f));
        card.addView(actionRow, new LinearLayout.LayoutParams(-1, -2));

        // Explicit D-pad navigation across SeekBar <-> Step Row <-> Action Row
        TextView[] actionBtns = {captureBtn, clearBtn, doneBtn};
        bar.setNextFocusDownId(stepBtns[3].getId());
        bar.setNextFocusUpId(bar.getId());
        for (int i = 0; i < stepBtns.length; i++) {
            stepBtns[i].setNextFocusLeftId(stepBtns[Math.max(0, i - 1)].getId());
            stepBtns[i].setNextFocusRightId(stepBtns[Math.min(stepBtns.length - 1, i + 1)].getId());
            stepBtns[i].setNextFocusUpId(bar.getId());
            stepBtns[i].setNextFocusDownId(actionBtns[Math.min(2, i / 2)].getId());
        }
        for (int i = 0; i < actionBtns.length; i++) {
            actionBtns[i].setNextFocusLeftId(actionBtns[Math.max(0, i - 1)].getId());
            actionBtns[i].setNextFocusRightId(
                    actionBtns[Math.min(actionBtns.length - 1, i + 1)].getId());
            actionBtns[i].setNextFocusUpId(
                    stepBtns[Math.min(stepBtns.length - 1, i * 2 + 1)].getId());
            actionBtns[i].setNextFocusDownId(actionBtns[i].getId());
        }

        bar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    public void onStartTrackingTouch(SeekBar s) {}

                    public void onStopTrackingTouch(SeekBar s) {}

                    public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                        if (fromUser) commitSec.accept(progress);
                    }
                });

        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, null);
        dlg.setOnDismissListener(
                d -> {
                    if (owner != null) {
                        if (owner.activeDialog == dlg) {
                            owner.activeDialog = null;
                            owner.dialogOpen = false;
                            a.scheduleHide();
                            if (a.ui != null) {
                                a.ui.post(
                                        () -> {
                                            if (a.playbackControls == owner && !owner.dialogOpen) {
                                                owner.restoreToolbarFocusAfterSubmenu();
                                                owner.refreshTooltipForCurrentFocus();
                                            }
                                        });
                            }
                        }
                    }
                    if (mutatedRef[0] && onChanged != null) {
                        onChanged.run();
                    }
                    TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, owner != null);
                });

        dlg.setContentView(
                card,
                new android.view.ViewGroup.LayoutParams(
                        cardWidth, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.show();
        final Window window = dlg.getWindow();
        if (window != null) {
            window.getDecorView().setTag("app-dialog");
            window.getDecorView().setPadding(0, 0, 0, 0);
            window.getDecorView().setMinimumWidth(0);
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(cardWidth, android.view.WindowManager.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.CENTER);
            android.view.WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.60f;
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(lp);
        }
        card.post(
                () -> {
                    if (savedSec == 0 && hasCapture) {
                        captureBtn.requestFocus();
                    } else {
                        stepBtns[3].requestFocus();
                    }
                });
    }

    private static TextView makeSkipDialogAction(
            MainActivity a, String label, String tag, int idleBg, int idleFg, Runnable onClick) {
        final TextView b = a.text(label, 14f, idleFg);
        b.setId(View.generateViewId());
        b.setTag(tag);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(a.dp(6), 0, a.dp(6), 0);
        b.setFocusable(true);
        b.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        styleSkipDialogPill(a, b, false, idleBg, idleFg);
        b.setOnFocusChangeListener((v, f) -> styleSkipDialogPill(a, b, f, idleBg, idleFg));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private static void styleSkipDialogPill(
            MainActivity a, TextView b, boolean focused, int idleBg, int idleFg) {
        android.graphics.drawable.GradientDrawable gd =
                a.bg(focused ? MainActivity.WHITE : idleBg, 11);
        gd.setStroke(Math.max(1, a.dp(focused ? 1.5f : 0.7f)), focused ? 0xFFE6E8EC : 0x24ffffff);
        b.setBackground(gd);
        b.setTextColor(focused ? 0xff101614 : idleFg);
    }
}
