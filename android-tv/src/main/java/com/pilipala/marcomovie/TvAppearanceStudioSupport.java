package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;

/**
 * TV Home sections capsule, background glow studio, custom glow color tuner, and wallpaper
 * settings UI extracted from {@link SettingsScreen}.
 */
final class TvAppearanceStudioSupport {
    private TvAppearanceStudioSupport() {}

    static void addTvHomeSectionsCapsuleCard(final SettingsScreen host) {
        KinoAppearanceStudioUiSupport.addTvHomeSectionsCapsuleCard(host);
    }

    static void addTvBackgroundStudioInline(final SettingsScreen host, boolean compact) {
        final MainActivity a = host.a;
        if (a == null || a.prefs == null || a.body == null) return;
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
                            () -> KinoAppearanceStudioUiSupport.showCustomGlowTunerDialog(host));
            themeHead.addView(customBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
            themeCard.addView(themeHead, new LinearLayout.LayoutParams(-1, -2));
            a.gap(themeCard, 16);

            for (int r = 0; r < 2; r++) {
                LinearLayout gridRow = a.row();
                gridRow.setClipChildren(false);
                gridRow.setClipToPadding(false);
                for (int c = 0; c < 3; c++) {
                    final int idx = r * 3 + c;
                    if (idx >= HomeAmbient.PRESET_NAMES.length) continue;
                    final boolean isSelected =
                            mode == Prefs.BG_MODE_GRADIENT && currentPreset == idx;
                    LinearLayout swatch =
                            KinoAppearanceStudioUiSupport.buildGlowPresetCard(
                                    host,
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
