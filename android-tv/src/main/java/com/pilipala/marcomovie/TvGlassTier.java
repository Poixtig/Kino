// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;

/**
 * Tiered Apple TV (tvOS) Liquid Glass surface & frameless loading scrim factory tailored for Android
 * 6.0+ TVs (API 23+). Never forces expensive per-frame backdrop capture on low-RAM boxes or during
 * fullscreen video playback.
 */
final class TvGlassTier {
    static final int PREF_AUTO = 0;
    static final int PREF_CINEMA = 1;
    static final int PREF_BALANCED = 2;
    static final int PREF_MINIMAL = 3;

    static final int TIER_MINIMAL = 0;
    static final int TIER_BALANCED = 1;
    static final int TIER_CINEMA = 2;

    private TvGlassTier() {}

    static int clampPref(int pref) {
        return Math.max(PREF_AUTO, Math.min(PREF_MINIMAL, pref));
    }

    /** Pure-JVM glass tier resolver deterministic across API levels, RAM classes, and prefs. */
    static int resolveEffectiveTier(
            int savedPref, boolean reduceTransparency, boolean isLowRam, int sdkInt) {
        return resolveEffectiveTier(savedPref, reduceTransparency, isLowRam, sdkInt, false);
    }

    /**
     * Extended resolver that also caps AUTO mode to TIER_BALANCED on weak single-core TV GPUs
     * (e.g. Mali-G52 MC1 on entry/mid-tier TV SoCs) so 4K cross-window Gaussian blur never stalls UI frames.
     */
    static int resolveEffectiveTier(
            int savedPref,
            boolean reduceTransparency,
            boolean isLowRam,
            int sdkInt,
            boolean weakTvGpu) {
        if (reduceTransparency) return TIER_MINIMAL;
        int pref = clampPref(savedPref);
        if (pref == PREF_MINIMAL) return TIER_MINIMAL;
        if (pref == PREF_CINEMA) return isLowRam ? TIER_BALANCED : TIER_CINEMA;
        if (pref == PREF_BALANCED) return TIER_BALANCED;
        if (isLowRam) return TIER_MINIMAL;
        if (weakTvGpu) return TIER_BALANCED;
        return sdkInt >= 31 ? TIER_CINEMA : TIER_BALANCED;
    }

    private static volatile Boolean cachedWeakTvGpu;

    /** Pure-JVM helper for weak TV GPU / 32-bit TV SoC detection. */
    static boolean isWeakTvGpuSignature(String hwLower, boolean has64BitAbi) {
        if (!has64BitAbi) return true;
        if (hwLower == null || hwLower.isEmpty()) return false;
        return hwLower.contains("mt96")
                || hwLower.contains("mt58")
                || hwLower.contains("m73")
                || hwLower.contains("m76")
                || hwLower.contains("mstar")
                || hwLower.contains("amlogic")
                || hwLower.contains("meson")
                || hwLower.contains("mali-g52")
                || hwLower.contains("mali-g31")
                || hwLower.contains("mali-450")
                || hwLower.contains("g52");
    }

    static boolean isWeakTvGpu() {
        Boolean cached = cachedWeakTvGpu;
        if (cached != null) return cached;
        String hw =
                (Build.HARDWARE + " " + Build.BOARD + " " + Build.DEVICE + " " + Build.MODEL)
                        .toLowerCase(java.util.Locale.US);
        if (Build.VERSION.SDK_INT >= 31) {
            hw = hw + " " + String.valueOf(Build.SOC_MODEL).toLowerCase(java.util.Locale.US);
        }
        boolean has64BitAbi =
                Build.SUPPORTED_64_BIT_ABIS != null && Build.SUPPORTED_64_BIT_ABIS.length > 0;
        boolean weak = isWeakTvGpuSignature(hw, has64BitAbi);
        cachedWeakTvGpu = weak;
        return weak;
    }

    static String tierSummaryLabel(int savedPref, int effectiveTier) {
        int pref = clampPref(savedPref);
        String activeName =
                effectiveTier == TIER_CINEMA
                        ? "影院通透"
                        : (effectiveTier == TIER_BALANCED ? "平衡柔光" : "极简省电");
        switch (pref) {
            case PREF_CINEMA:
                return "影院通透玻璃 · 多层镜面高光";
            case PREF_BALANCED:
                return "平衡柔光玻璃 · 60fps 流畅";
            case PREF_MINIMAL:
                return "极简高对比 · 省电低占用";
            default:
                return "自动推荐（当前：" + activeName + "）";
        }
    }

    static int currentTier(MainActivity a) {
        if (a == null || a.prefs == null) return TIER_BALANCED;
        int pref = a.prefs.getInt(Prefs.TV_GLASS_TIER, PREF_AUTO);
        boolean reduceTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        return resolveEffectiveTier(
                pref, reduceTrans, a.isLowRamTv(), Build.VERSION.SDK_INT, isWeakTvGpu());
    }

    /**
     * Multi-layer specular Liquid Glass capsule drawable for TV top nav, player HUD dock, and
     * floating action pills. Layer 1 adds a crisp top specular rim over the tinted glass body.
     */
    static Drawable createLiquidCapsule(
            MainActivity a, float radiusPx, int tier, boolean elevated) {
        int[] baseColors;
        int rimColor;
        int specularTop;
        if (tier == TIER_MINIMAL) {
            baseColors = new int[] {0xf41a1e28, 0xf4131720};
            rimColor = 0x44ffffff;
            specularTop = 0;
        } else if (tier == TIER_CINEMA) {
            baseColors =
                    elevated
                            ? new int[] {0xc41a2130, 0xae101520}
                            : new int[] {0xb0171e2c, 0x9c0f1520};
            rimColor = 0x4aeef6ff;
            specularTop = 0x26ffffff;
        } else {
            baseColors =
                    elevated
                            ? new int[] {0xdc181e2b, 0xce111520}
                            : new int[] {0xc8161c28, 0xba10141f};
            rimColor = 0x38e8ecf2;
            specularTop = 0x1affffff;
        }

        GradientDrawable base =
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors);
        base.setCornerRadius(radiusPx);
        int strokePx = Math.max(1, a != null ? a.dp(0.95f) : 1);
        base.setStroke(strokePx, rimColor);

        if (specularTop == 0) {
            return base;
        }

        GradientDrawable highlight =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {specularTop, 0x06ffffff, Color.TRANSPARENT});
        highlight.setCornerRadius(Math.max(0f, radiusPx - strokePx));

        LayerDrawable layered = new LayerDrawable(new Drawable[] {base, highlight});
        int inset = Math.max(1, strokePx);
        layered.setLayerInset(1, inset, inset, inset, inset);
        return layered;
    }

    static void frostWindow(MainActivity a, android.view.Window window) {
        if (window == null
                || !a.isTvDevice()
                || Build.VERSION.SDK_INT < 31
                || currentTier(a) != TIER_CINEMA) return;
        // Never run 4K cross-window Gaussian blur on top of active fullscreen video decoding.
        if (a.current != null && a.current.player && !a.miniMode && a.player != null) return;
        FrostApi31.apply(a, window);
    }

    private static final class FrostApi31 {
        static void apply(MainActivity a, android.view.Window window) {
            if (!a.getWindowManager().isCrossWindowBlurEnabled()) return;
            android.view.WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.setBlurBehindRadius(a.dp(16));
            attrs.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            window.setAttributes(attrs);
        }
    }

    /** Liquid Glass surface for modal dialogs, playback error panels, and guide cards. */
    static Drawable createLiquidPanel(MainActivity a, float radiusPx, int tier) {
        int[] baseColors;
        int rimColor;
        int specularTop;
        if (tier == TIER_MINIMAL) {
            baseColors = new int[] {0xf7181c24, 0xf7131720};
            rimColor = 0x48ffffff;
            specularTop = 0;
        } else if (tier == TIER_CINEMA) {
            baseColors = new int[] {0xe0171f2e, 0xd4101622};
            rimColor = 0x42eaf3ff;
            specularTop = 0x1effffff;
        } else {
            baseColors = new int[] {0xee161c28, 0xe610141e};
            rimColor = 0x38e8ecf2;
            specularTop = 0x16ffffff;
        }

        GradientDrawable base =
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors);
        base.setCornerRadius(radiusPx);
        int strokePx = Math.max(1, a != null ? a.dp(1) : 1);
        base.setStroke(strokePx, rimColor);
        if (specularTop == 0) {
            return base;
        }

        GradientDrawable highlight =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {specularTop, 0x05ffffff, Color.TRANSPARENT});
        highlight.setCornerRadius(Math.max(0f, radiusPx - strokePx));
        LayerDrawable layered = new LayerDrawable(new Drawable[] {base, highlight});
        layered.setLayerInset(1, strokePx, strokePx, strokePx, strokePx);
        return layered;
    }

    /**
     * Borderless soft radial vignette behind the centered playback loader — removes the awkward
     * rectangular outline while preserving speed text readability on bright frames.
     */
    static GradientDrawable framelessLoadingScrim(MainActivity a) {
        GradientDrawable radial = new GradientDrawable();
        radial.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        radial.setGradientCenter(0.5f, 0.5f);
        radial.setGradientRadius(a != null ? a.dp(84) : 168);
        radial.setColors(new int[] {0x780d1017, 0x3a0d1017, Color.TRANSPARENT});
        return radial;
    }
}
