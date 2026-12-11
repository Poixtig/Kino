// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import com.poixtig.kino.ui.KinoApertureRenderer;

/**
 * Kino A1 Optical-Balance {@code K} + upper-right red dot loader backed by Kotlin
 * {@link KinoApertureRenderer}.
 */
public final class BrandLogoLoaderView extends View {
    public static final float[] SPROCKET_RATIOS = {0.16f, 0.27f, 0.38f, 0.72f, 0.84f};

    private static final float CYCLE_SECONDS = MotionTokens.DURATION_LOGO_LOOP_MS / 1000f;

    private final KinoApertureRenderer renderer = new KinoApertureRenderer();
    private final MainActivity hostActivity;
    private Boolean reducedMotionOverride;
    private boolean active = true;
    private boolean loopRunning;
    private float phase;

    private final MotionLoop.Step frameStep = this::advanceFrame;

    public BrandLogoLoaderView(Context context) {
        super(context);
        setTag("brand-logo-loader");
        setFocusable(false);
        setContentDescription("正在加载");
        this.hostActivity = (context instanceof MainActivity) ? (MainActivity) context : null;
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    public static float computeStrokeFraction(float phase, boolean reducedMotion) {
        if (reducedMotion) return 1f;
        float p = clamp01(phase);
        if (p >= 0.56f) return 1f;
        return KinoApertureRenderer.easeInOutCubic(p / 0.56f);
    }

    public static float computeSheenProgress(float phase, boolean reducedMotion) {
        if (reducedMotion) return -1f;
        float p = clamp01(phase);
        if (p > 0.72f) return -1f;
        return KinoApertureRenderer.easeInOutCubic(p / 0.72f);
    }

    public static float computeRibbonAlpha(float phase, boolean reducedMotion) {
        float p = clamp01(phase);
        if (reducedMotion) {
            float minA = MotionTokens.REDUCE_MOTION_LOGO_MIN_ALPHA;
            float maxA = MotionTokens.REDUCE_MOTION_LOGO_MAX_ALPHA;
            return minA + (maxA - minA) * (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * p));
        }
        return 1f;
    }

    public static boolean shouldRunLoop(
            boolean attached, boolean viewVisible, boolean windowVisible, boolean active) {
        return attached && viewVisible && windowVisible && active;
    }

    public void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        syncLoop();
    }

    public static boolean resolveEffectiveReducedMotion(
            Boolean explicitOverride, boolean hostReduced) {
        return explicitOverride != null ? explicitOverride.booleanValue() : hostReduced;
    }

    private boolean isReducedMotionEffective() {
        return resolveEffectiveReducedMotion(
                reducedMotionOverride, hostActivity != null && hostActivity.reduced);
    }

    public void setReducedMotion(boolean reduced) {
        Boolean next = Boolean.valueOf(reduced);
        if (next.equals(this.reducedMotionOverride)) return;
        this.reducedMotionOverride = next;
        invalidate();
    }

    public boolean isLoopRunning() {
        return loopRunning;
    }

    private boolean canAnimate() {
        return shouldRunLoop(
                UiCompat.isAttached(this),
                getVisibility() == View.VISIBLE && isShown(),
                getWindowVisibility() == View.VISIBLE,
                active);
    }

    private void syncLoop() {
        if (canAnimate()) {
            if (!loopRunning) {
                loopRunning = true;
                MotionLoop.add(frameStep);
            }
        } else if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(frameStep);
        }
    }

    private boolean advanceFrame(float dtSeconds) {
        if (!canAnimate()) {
            loopRunning = false;
            return false;
        }
        phase = (phase + Math.min(dtSeconds, 0.05f) / CYCLE_SECONDS) % 1f;
        invalidate();
        return true;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = getResources().getDisplayMetrics().density;
        int defaultPx = Math.max(1, Math.round(46f * density));
        setMeasuredDimension(
                resolveSize(defaultPx, widthMeasureSpec),
                resolveSize(defaultPx, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            renderer.rebuild(w, h, getResources().getDisplayMetrics().density);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        boolean reducedNow = isReducedMotionEffective();
        renderer.draw(
                canvas,
                w,
                phase,
                computeRibbonAlpha(phase, reducedNow),
                computeSheenProgress(phase, reducedNow),
                reducedNow);
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        syncLoop();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncLoop();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncLoop();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(frameStep);
        }
        super.onDetachedFromWindow();
    }
}
