package com.pilipala.marcomovie;

import android.graphics.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;

/**
 * TV Home sections capsule, background glow studio, custom glow color tuner, and wallpaper
 * settings UI extracted from {@link SettingsScreen}.
 */
final class TvAppearanceStudioSupport {
    private TvAppearanceStudioSupport() {}

    static void addTvHomeSectionsCapsuleCard(final SettingsScreen host) {
        final MainActivity a = host.a;
        boolean reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        LinearLayout card = a.vertical();
        card.setTag(TvHomeSections.SETTINGS_GROUP_TAG);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(16));
        card.setBackground(
                TvV17Surface.rounded(
                        reducedTrans ? 0xee1c212b : 0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

        LinearLayout head = a.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = a.text("首页展示板块", 15.5f, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        head.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView countBadge = a.text(TvHomeSections.summaryLabel(a), 11.5f, 0xd8d8e6ff);
        countBadge.setTypeface(null, Typeface.BOLD);
        countBadge.setSingleLine(true);
        countBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        countBadge.setBackground(TvV17Surface.rounded(0x24ffffff, a.dp(999), 0x30ffffff, a.dp(1)));
        head.addView(countBadge, new LinearLayout.LayoutParams(-2, -2));
        card.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView subView =
                a.text("自由控制首页各板块的显示与收起（关闭「近期热剧」并保留「未完待续」时，未完待续将自动铺满整行）", 12f, 0xa6ebebf5);
        subView.setPadding(0, a.dp(5), 0, a.dp(14));
        card.addView(subView, new LinearLayout.LayoutParams(-1, -2));

        java.util.List<TvHomeSections.SectionSpec> specs = TvHomeSections.ALL_SPECS;
        int cols = 2;
        int totalRows = (specs.size() + cols - 1) / cols;
        final int idleStrokePx = Math.max(1, a.dp(1));
        for (int r = 0; r < totalRows; r++) {
            LinearLayout row = a.row();
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout prevCapsule = null;
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx >= specs.size()) {
                    LinearLayout.LayoutParams blankLp = new LinearLayout.LayoutParams(0, 1, 1f);
                    if (c > 0) blankLp.leftMargin = a.dp(12);
                    row.addView(new View(a), blankLp);
                    continue;
                }
                final TvHomeSections.SectionSpec spec = specs.get(idx);
                final boolean[] enabled = {TvHomeSections.isVisible(a, spec.id)};

                final LinearLayout capsule = a.row();
                capsule.setTag(TvHomeSections.TOGGLE_TAG_PREFIX + spec.id);
                capsule.setId(View.generateViewId());
                capsule.setGravity(Gravity.CENTER_VERTICAL);
                capsule.setPadding(a.dp(18), a.dp(10), a.dp(12), a.dp(10));
                capsule.setFocusable(true);
                capsule.setFocusableInTouchMode(true);
                capsule.setClickable(true);
                capsule.setContentDescription(spec.title + "，" + (enabled[0] ? "已开启" : "已关闭"));

                final TextView nameTv =
                        a.text(spec.title, 14f, enabled[0] ? MainActivity.WHITE : 0x99d0d6e4);
                nameTv.setTypeface(null, Typeface.BOLD);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                capsule.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

                final MobileShell.IosSwitchView capsuleSwitch =
                        new MobileShell.IosSwitchView(a, enabled[0]);
                LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(a.dp(44), a.dp(26));
                swLp.leftMargin = a.dp(10);
                capsule.addView(capsuleSwitch, swLp);

                final android.graphics.drawable.GradientDrawable capBg =
                        TvV17Surface.rounded(
                                enabled[0] ? 0x2a80c2ff : 0x16ffffff,
                                a.dp(999),
                                enabled[0] ? 0x5880c2ff : 0x22ffffff,
                                idleStrokePx);
                capsule.setBackground(capBg);

                final FocusMotion.SpringHandle capSpring =
                        FocusMotion.bindCustomSpring(
                                a,
                                capsule,
                                1.032f,
                                p -> {
                                    int baseFill = enabled[0] ? 0x2a80c2ff : 0x16ffffff;
                                    int baseStroke = enabled[0] ? 0x5880c2ff : 0x22ffffff;
                                    int baseText = enabled[0] ? MainActivity.WHITE : 0x99d0d6e4;
                                    capBg.setColor(FocusMotion.lerpColor(baseFill, 0xfff5f5f7, p));
                                    capBg.setStroke(
                                            idleStrokePx,
                                            FocusMotion.lerpColor(baseStroke, 0xffffffff, p));
                                    nameTv.setTextColor(
                                            FocusMotion.lerpColor(baseText, 0xff101013, p));
                                });
                capsule.setOnFocusChangeListener((v, f) -> capSpring.setFocused(f));
                a.pressFeedback(capsule);
                capsule.setOnClickListener(
                        v -> {
                            boolean next = !enabled[0];
                            if (!TvHomeSections.setVisible(a, spec.id, next)) {
                                a.toast("至少保留 1 个首页展示板块");
                                return;
                            }
                            enabled[0] = next;
                            capsuleSwitch.setChecked(next, !a.reduced);
                            capsule.setContentDescription(
                                    spec.title + "，" + (next ? "已开启" : "已关闭"));
                            capSpring.refresh();
                            countBadge.setText(TvHomeSections.summaryLabel(a));
                        });

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, a.dp(46), 1f);
                if (c > 0) cLp.leftMargin = a.dp(12);
                row.addView(capsule, cLp);
                if (c == 0) {
                    host.registerTvRightControl(capsule);
                } else if (prevCapsule != null) {
                    prevCapsule.setNextFocusRightId(capsule.getId());
                    capsule.setNextFocusLeftId(prevCapsule.getId());
                }
                prevCapsule = capsule;
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (r + 1 < totalRows) rowLp.bottomMargin = a.dp(10);
            card.addView(row, rowLp);
        }

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.bottomMargin = a.dp(18);
        a.body.addView(card, cardLp);
    }

    static void addTvBackgroundStudioInline(final SettingsScreen host, boolean compact) {
        final MainActivity a = host.a;
        final int mode = HomeAmbient.effectiveBgMode(a);
        final int currentPreset = Prefs.clampGlowPreset(a.prefs.getInt(Prefs.TV_GLOW_PRESET, 0));
        final int currentStrength = a.prefs.getInt(Prefs.TV_AMBIENT_PERCENT, 75);

        // Card 1: Background Mode Selector + Strength Controls
        LinearLayout studioCard = a.vertical();
        studioCard.setClipChildren(false);
        studioCard.setClipToPadding(false);
        studioCard.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(16));
        studioCard.setBackground(TvV17Surface.rounded(0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

        TextView modeHeader = a.text("背景渲染模式", 15, MainActivity.WHITE);
        modeHeader.setTypeface(null, Typeface.BOLD);
        studioCard.addView(modeHeader);
        TextView modeSub = a.text("选择封面自适应柔光、自定义柔光渐变或手机扫码上传壁纸，切换即时生效", 12, 0xa6ebebf5);
        modeSub.setPadding(0, a.dp(4), 0, a.dp(12));
        studioCard.addView(modeSub);

        LinearLayout modeRow = a.row();
        modeRow.setClipChildren(false);
        modeRow.setClipToPadding(false);
        String[] modeLabels = {"封面自适应柔光", "自定义柔光渐变", "图片壁纸", "纯深色"};
        int[] modeValues = {
            Prefs.BG_MODE_ADAPTIVE,
            Prefs.BG_MODE_GRADIENT,
            Prefs.BG_MODE_WALLPAPER,
            Prefs.BG_MODE_DARK
        };
        for (int i = 0; i < modeLabels.length; i++) {
            final int targetMode = modeValues[i];
            Button pill =
                    host.makeStudioPill(
                            modeLabels[i],
                            "tv-bg-mode:" + targetMode,
                            mode == targetMode,
                            () -> {
                                if (targetMode == Prefs.BG_MODE_WALLPAPER
                                        && !new File(a.getFilesDir(), "wallpaper.jpg").exists()) {
                                    new WallpaperUploadDialog(a, a::refresh).show();
                                    return;
                                }
                                host.applyTvBackgroundMode(targetMode);
                            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(40));
            if (i > 0) lp.leftMargin = a.dp(10);
            modeRow.addView(pill, lp);
            if (i == 0) host.registerTvRightControl(pill);
        }
        studioCard.addView(modeRow, new LinearLayout.LayoutParams(-1, -2));

        // Strength pills when glow is active
        if (mode == Prefs.BG_MODE_ADAPTIVE || mode == Prefs.BG_MODE_GRADIENT) {
            a.gap(studioCard, 14);
            LinearLayout strengthRow = a.row();
            strengthRow.setClipChildren(false);
            strengthRow.setClipToPadding(false);
            TextView sLabel = a.text("柔光浓度", 13.5f, 0xc8ebebf5);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.rightMargin = a.dp(14);
            strengthRow.addView(sLabel, slp);
            String[] sLabels = {"柔和微光", "标准柔光", "浓郁流光"};
            int[] sVals = {35, 75, 100};
            int activeIdx = currentStrength <= 50 ? 0 : (currentStrength <= 85 ? 1 : 2);
            for (int i = 0; i < sLabels.length; i++) {
                final int val = sVals[i];
                Button sb =
                        host.makeStudioPill(
                                sLabels[i],
                                "tv-glow-strength:" + val,
                                activeIdx == i,
                                () -> {
                                    a.prefs.edit().putInt(Prefs.TV_AMBIENT_PERCENT, val).apply();
                                    if (a.homeAmbient != null) {
                                        a.homeAmbient.setStrength(Prefs.tvAmbientStrength(val));
                                    }
                                    a.refresh();
                                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(36));
                if (i > 0) lp.leftMargin = a.dp(8);
                strengthRow.addView(sb, lp);
                if (i == 0) host.registerTvRightControl(sb);
            }
            studioCard.addView(strengthRow, new LinearLayout.LayoutParams(-1, -2));
        }

        LinearLayout.LayoutParams studioLp = new LinearLayout.LayoutParams(-1, -2);
        studioLp.bottomMargin = a.dp(20);
        a.body.addView(studioCard, studioLp);

        // Card 2: Apple TV Soft Glow Preset Grid (2x3) + Custom Color Tuner
        if (!compact || mode == Prefs.BG_MODE_GRADIENT) {
            LinearLayout themeCard = a.vertical();
            themeCard.setClipChildren(false);
            themeCard.setClipToPadding(false);
            themeCard.setPadding(a.dp(22), a.dp(20), a.dp(22), a.dp(20));
            themeCard.setBackground(
                    TvV17Surface.rounded(0x991a1f29, a.dp(18), 0x24ffffff, a.dp(1)));

            LinearLayout themeHead = a.row();
            themeHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView themeTitle = a.text("客厅全局渐变柔光主题", 15.5f, MainActivity.WHITE);
            themeTitle.setTypeface(null, Typeface.BOLD);
            themeHead.addView(themeTitle, new LinearLayout.LayoutParams(0, -2, 1f));
            Button customBtn =
                    host.makeStudioPill(
                            "自定义颜色调节",
                            "tv-glow-custom-tuner",
                            mode == Prefs.BG_MODE_GRADIENT
                                    && currentPreset == HomeAmbient.PRESET_CUSTOM,
                            () -> showCustomGlowTunerDialog(host));
            themeHead.addView(customBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
            themeCard.addView(themeHead, new LinearLayout.LayoutParams(-1, -2));
            a.gap(themeCard, 16);

            for (int r = 0; r < 2; r++) {
                LinearLayout gridRow = a.row();
                gridRow.setClipChildren(false);
                gridRow.setClipToPadding(false);
                for (int c = 0; c < 3; c++) {
                    final int idx = r * 3 + c;
                    final boolean isSelected =
                            mode == Prefs.BG_MODE_GRADIENT && currentPreset == idx;
                    LinearLayout swatch =
                            buildGlowPresetCard(host, 
                                    idx,
                                    HomeAmbient.PRESET_NAMES[idx],
                                    HomeAmbient.PRESET_SUBTITLES[idx],
                                    HomeAmbient.PRESET_LEFT[idx],
                                    HomeAmbient.PRESET_RIGHT[idx],
                                    isSelected);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                    if (c < 2) lp.rightMargin = a.dp(14);
                    gridRow.addView(swatch, lp);
                    if (c == 0) host.registerTvRightControl(swatch);
                }
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (r == 0) rowLp.bottomMargin = a.dp(14);
                themeCard.addView(gridRow, rowLp);
            }

            LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(-1, -2);
            themeLp.bottomMargin = a.dp(20);
            a.body.addView(themeCard, themeLp);
        }
    }

    private static LinearLayout buildGlowPresetCard(
            final SettingsScreen host,
            final int index,
            String name,
            String subtitle,
            final int leftColor,
            final int rightColor,
            final boolean selected) {
        final MainActivity a = host.a;
        final LinearLayout card = a.vertical();
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
        card.setTag("tv-glow-preset:" + index);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setClickable(true);
        a.pressFeedback(card);

        // Two-tone gradient preview bar
        FrameLayout previewBox = new FrameLayout(a);
        android.graphics.drawable.GradientDrawable grad =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {leftColor, rightColor});
        grad.setCornerRadius(a.dp(10));
        previewBox.setBackground(grad);
        if (selected) {
            TextView badge = a.text("✓ 当前", 10.5f, MainActivity.WHITE);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            badge.setBackground(a.bg(0xbb101318, 10));
            FrameLayout.LayoutParams blp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            blp.topMargin = a.dp(6);
            blp.rightMargin = a.dp(6);
            previewBox.addView(badge, blp);
        }
        card.addView(previewBox, new LinearLayout.LayoutParams(-1, a.dp(50)));
        a.gap(card, 9);

        LinearLayout titleRow = a.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot1 = new View(a);
        dot1.setBackground(a.bg(leftColor, 6));
        LinearLayout.LayoutParams d1 = new LinearLayout.LayoutParams(a.dp(9), a.dp(9));
        d1.rightMargin = a.dp(5);
        titleRow.addView(dot1, d1);
        View dot2 = new View(a);
        dot2.setBackground(a.bg(rightColor, 6));
        LinearLayout.LayoutParams d2 = new LinearLayout.LayoutParams(a.dp(9), a.dp(9));
        d2.rightMargin = a.dp(8);
        titleRow.addView(dot2, d2);
        final TextView titleView = a.text(name, 14, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleRow.addView(titleView);
        card.addView(titleRow);

        final TextView subView = a.text(subtitle, 11, 0xa8ebebf5);
        subView.setSingleLine(true);
        subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subView.setPadding(0, a.dp(3), 0, 0);
        card.addView(subView);

        final int restBg = selected ? 0x36ffffff : 0x5512161f;
        final int restStroke = selected ? 0x9980c2ff : 0x22ffffff;
        final int idleStrokePx = Math.max(1, a.dp(1));
        final int focusStrokePx = Math.max(2, a.dp(2));
        final android.graphics.drawable.GradientDrawable cardBg =
                TvV17Surface.rounded(restBg, a.dp(14), restStroke, idleStrokePx);
        card.setBackground(cardBg);
        final FocusMotion.SpringHandle cardSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        card,
                        1.032f,
                        p -> {
                            cardBg.setColor(FocusMotion.lerpColor(restBg, 0xfff5f5f7, p));
                            cardBg.setStroke(
                                    p > 0.5f ? focusStrokePx : idleStrokePx,
                                    FocusMotion.lerpColor(restStroke, 0xffffffff, p));
                            titleView.setTextColor(
                                    FocusMotion.lerpColor(MainActivity.WHITE, 0xff101013, p));
                            subView.setTextColor(FocusMotion.lerpColor(0xa8ebebf5, 0xff48484a, p));
                        });
        card.setOnFocusChangeListener(
                (v, focused) -> {
                    cardSpring.setFocused(focused);
                    if (focused && a.homeAmbient != null) {
                        a.homeAmbient.previewCustomColors(leftColor, rightColor);
                    }
                });
        card.setOnClickListener(
                v -> {
                    a.prefs
                            .edit()
                            .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                            .putInt(Prefs.TV_GLOW_PRESET, index)
                            .putBoolean(Prefs.WALLPAPER_ENABLED, false)
                            .putBoolean(Prefs.HOME_AMBIENT, true)
                            .apply();
                    a.refresh();
                });
        return card;
    }

    private static void showCustomGlowTunerDialog(final SettingsScreen host) {
        final MainActivity a = host.a;
        int[] active = HomeAmbient.activeGradientColors(a);
        final float[] leftHsv = new float[3];
        final float[] rightHsv = new float[3];
        Color.colorToHSV(active[0], leftHsv);
        Color.colorToHSV(active[1], rightHsv);
        if (leftHsv[1] < 0.15f) leftHsv[1] = 0.55f;
        if (leftHsv[2] < 0.25f) leftHsv[2] = 0.48f;
        if (rightHsv[1] < 0.15f) rightHsv[1] = 0.55f;
        if (rightHsv[2] < 0.25f) rightHsv[2] = 0.48f;

        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        final View previewBar = new View(a);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, a.dp(64));
        pLp.bottomMargin = a.dp(14);
        panel.addView(previewBar, pLp);

        final TextView leftHueVal = a.text("", 13, 0xd8ebebf5);
        final TextView leftSatVal = a.text("", 13, 0xd8ebebf5);
        final TextView rightHueVal = a.text("", 13, 0xd8ebebf5);
        final TextView rightSatVal = a.text("", 13, 0xd8ebebf5);

        Runnable syncPreview =
                () -> {
                    int lc = Color.HSVToColor(leftHsv);
                    int rc = Color.HSVToColor(rightHsv);
                    android.graphics.drawable.GradientDrawable gd =
                            new android.graphics.drawable.GradientDrawable(
                                    android.graphics.drawable.GradientDrawable.Orientation
                                            .LEFT_RIGHT,
                                    new int[] {lc, rc});
                    gd.setCornerRadius(a.dp(14));
                    gd.setStroke(a.dp(1), 0x44ffffff);
                    previewBar.setBackground(gd);
                    leftHueVal.setText(Math.round(leftHsv[0]) + "°");
                    leftSatVal.setText(Math.round(leftHsv[1] * 100) + "%");
                    rightHueVal.setText(Math.round(rightHsv[0]) + "°");
                    rightSatVal.setText(Math.round(rightHsv[1] * 100) + "%");
                    if (a.homeAmbient != null) {
                        a.homeAmbient.previewCustomColors(lc, rc);
                    }
                };

        addColorAdjustRow(host, 
                panel,
                "左上主光 · 色相",
                leftHueVal,
                () -> {
                    leftHsv[0] = (leftHsv[0] + 345f) % 360f;
                    syncPreview.run();
                },
                () -> {
                    leftHsv[0] = (leftHsv[0] + 15f) % 360f;
                    syncPreview.run();
                });
        addColorAdjustRow(host, 
                panel,
                "左上主光 · 饱和度",
                leftSatVal,
                () -> {
                    leftHsv[1] = Math.max(0.15f, leftHsv[1] - 0.1f);
                    syncPreview.run();
                },
                () -> {
                    leftHsv[1] = Math.min(0.85f, leftHsv[1] + 0.1f);
                    syncPreview.run();
                });
        addColorAdjustRow(host, 
                panel,
                "右下辅光 · 色相",
                rightHueVal,
                () -> {
                    rightHsv[0] = (rightHsv[0] + 345f) % 360f;
                    syncPreview.run();
                },
                () -> {
                    rightHsv[0] = (rightHsv[0] + 15f) % 360f;
                    syncPreview.run();
                });
        addColorAdjustRow(host, 
                panel,
                "右下辅光 · 饱和度",
                rightSatVal,
                () -> {
                    rightHsv[1] = Math.max(0.15f, rightHsv[1] - 0.1f);
                    syncPreview.run();
                },
                () -> {
                    rightHsv[1] = Math.min(0.85f, rightHsv[1] + 0.1f);
                    syncPreview.run();
                });

        syncPreview.run();

        new AppDialog.Builder(a)
                .setTitle("自定义柔光双色")
                .setView(panel)
                .setNegativeButton(
                        "取消",
                        (d, w) -> {
                            if (a.homeAmbient != null) a.homeAmbient.applyFromPrefs(true);
                        })
                .setPositiveButton(
                        "应用此柔光配色",
                        (d, w) -> {
                            int lc = Color.HSVToColor(leftHsv) & 0xFFFFFF;
                            int rc = Color.HSVToColor(rightHsv) & 0xFFFFFF;
                            a.prefs
                                    .edit()
                                    .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                                    .putInt(Prefs.TV_GLOW_PRESET, HomeAmbient.PRESET_CUSTOM)
                                    .putInt(Prefs.TV_GLOW_COLOR_LEFT, lc)
                                    .putInt(Prefs.TV_GLOW_COLOR_RIGHT, rc)
                                    .putBoolean(Prefs.WALLPAPER_ENABLED, false)
                                    .putBoolean(Prefs.HOME_AMBIENT, true)
                                    .apply();
                            a.refresh();
                            a.toast("自定义柔光配色已保存");
                        })
                .show();
    }

    private static void addColorAdjustRow(
            final SettingsScreen host,
            LinearLayout parent,
            String label,
            TextView valueText,
            Runnable onMinus,
            Runnable onPlus) {
        final MainActivity a = host.a;
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(4), 0, a.dp(4));
        TextView lbl = a.text(label, 14, MainActivity.WHITE);
        row.addView(lbl, new LinearLayout.LayoutParams(0, -2, 1f));
        Button minus = a.navButton("－", "tuner-minus-" + label, onMinus);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(a.dp(46), a.dp(36));
        row.addView(minus, ml);
        valueText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(a.dp(62), -2);
        row.addView(valueText, vl);
        Button plus = a.navButton("＋", "tuner-plus-" + label, onPlus);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(a.dp(46), a.dp(36));
        row.addView(plus, pl);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    static void wallpaper(final SettingsScreen host) {
        final MainActivity a = host.a;
        host.page("首页壁纸", "支持手机扫码上传本地高清图片、Apple TV 柔光渐变主题、自定义双色调节与剧集封面色调自适应。");
        if (a.isTvDevice()) {
            addTvBackgroundStudioInline(host, false);
            host.link(
                    "手机扫码上传替换壁纸",
                    "同一 Wi-Fi 下手机扫码，直接从相册选图传到电视",
                    "wallpaper-qr-upload",
                    () -> new WallpaperUploadDialog(a, a::refresh).show());
        }
        host.link("选择本地图片", "JPG、PNG、WebP", "wallpaper-file", () -> host.pick(44, "image/*", false));
        host.link("从图片地址导入", "输入你自己的 HTTP / HTTPS 图片地址", "wallpaper-url", host::wallpaperUrl);
        host.ints(
                "壁纸压暗",
                Prefs.WALLPAPER_DIM,
                new String[] {"轻 · 40%", "适中 · 60%", "深 · 80%"},
                new int[] {40, 60, 80},
                60);
        host.link(
                "切换为封面自适应柔光",
                "跟随首页选中的剧集封面主色调自动渲染柔光背景",
                "wallpaper-reset",
                () -> host.applyTvBackgroundMode(Prefs.BG_MODE_ADAPTIVE));
        if (new File(a.getFilesDir(), "wallpaper.jpg").exists())
            host.link(
                    "启用已保存的图片壁纸",
                    "使用上次上传或导入的图片",
                    "wallpaper-enable",
                    () -> host.applyTvBackgroundMode(Prefs.BG_MODE_WALLPAPER));
    }
}
