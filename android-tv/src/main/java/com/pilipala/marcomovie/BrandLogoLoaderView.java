// Copyright (C) 2026 Poixtig / Kino (based on MarcoMovie)
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Kino A1 Optical-Balance {@code K} + upper-right solid red dot ({@code #FF3B30}) loader with
 * Aperture Sweep cinema light beam animation.
 *
 * <ul>
 *   <li>Cycle period: {@code 1600ms} ({@link MotionTokens#DURATION_LOGO_LOOP_MS}). A diagonal 22-deg
 *       specular light beam sweeps smoothly across the {@code K} silhouette while the upper-right
 *       tally dot softly breathes and a hairline cinema progress bar glides below.
 *   <li>Reduce motion ({@code Prefs.REDUCED}): renders static A1 mark with gentle opacity breathing
 *       between {@code 0.72} and {@code 1.0}.
 *   <li>Zero per-frame allocations in {@link #onDraw(Canvas)}, and stops {@link MotionLoop}
 *       immediately when detached, invisible, window-hidden, or inactive.
 * </ul>
 */
public final class BrandLogoLoaderView extends View {
    public static final float[] SPROCKET_RATIOS = {0.16f, 0.27f, 0.38f, 0.72f, 0.84f};

    private static final float CYCLE_SECONDS = MotionTokens.DURATION_LOGO_LOOP_MS / 1000f;
    private static final int COLOR_K_WHITE = 0xFFFFFFFF;
    private static final int COLOR_TALLY_RED = 0xFFFF3B30;
    private static final int COLOR_BAR_TRACK = 0x22FFFFFF;

    // Exact A1 Optical-Balance K polygon in 100x100 normalized viewBox
    private static final float[] K_POINTS = {
        25.5f, 21.0f,
        38.0f, 21.0f,
        38.0f, 47.2f,
        61.2f, 21.0f,
        76.2f, 21.0f,
        51.4f, 48.8f,
        78.5f, 79.0f,
        62.4f, 79.0f,
        38.0f, 52.4f,
        38.0f, 79.0f,
        25.5f, 79.0f
    };
    private static final float DOT_CX_NORM = 78.5f;
    private static final float DOT_CY_NORM = 24.5f;
    private static final float DOT_R_NORM = 7.2f;

    private final Path kPath = new Path();
    private final Paint kPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barSweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix sheenMatrix = new Matrix();
    private final Matrix barMatrix = new Matrix();
    private final RectF barTrackRect = new RectF();
    private final RectF barFillRect = new RectF();

    private LinearGradient sheenGradient;
    private LinearGradient barGradient;
    private float dotCx;
    private float dotCy;
    private float dotRadius;
    private float barRadius;
    private float barWidth;
    private float barLeft;
    private boolean showBar;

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

        kPaint.setStyle(Paint.Style.FILL);
        kPaint.setColor(COLOR_K_WHITE);

        sheenPaint.setStyle(Paint.Style.FILL);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(COLOR_TALLY_RED);

        barTrackPaint.setStyle(Paint.Style.FILL);
        barTrackPaint.setColor(COLOR_BAR_TRACK);

        barSweepPaint.setStyle(Paint.Style.FILL);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float easeInOutCubic(float t) {
        float x = clamp01(t);
        if (x < 0.5f) {
            return 4f * x * x * x;
        }
        float inv = -2f * x + 2f;
        return 1f - (inv * inv * inv) * 0.5f;
    }

    /** Normalized traced fraction {@code [0, 1]} retained for compatibility with motion checks. */
    public static float computeStrokeFraction(float phase, boolean reducedMotion) {
        if (reducedMotion) return 1f;
        float p = clamp01(phase);
        if (p >= 0.56f) return 1f;
        return easeInOutCubic(p / 0.56f);
    }

    /** Normalized diagonal aperture sweep progress {@code [0, 1]}, or {@code -1} when inactive. */
    public static float computeSheenProgress(float phase, boolean reducedMotion) {
        if (reducedMotion) return -1f;
        float p = clamp01(phase);
        if (p > 0.72f) return -1f;
        return easeInOutCubic(p / 0.72f);
    }

    /**
     * Brand mark opacity at {@code phase}. Under {@code reducedMotion}, breathes gently within
     * {@code [0.72, 1.0]}.
     */
    public static float computeRibbonAlpha(float phase, boolean reducedMotion) {
        float p = clamp01(phase);
        if (reducedMotion) {
            float minA = MotionTokens.REDUCE_MOTION_LOGO_MIN_ALPHA;
            float maxA = MotionTokens.REDUCE_MOTION_LOGO_MAX_ALPHA;
            return minA + (maxA - minA) * (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * p));
        }
        return 1f;
    }

    /** Pure lifecycle predicate controlling whether the 1.6s loader clock may tick. */
    public static boolean shouldRunLoop(
            boolean attached, boolean viewVisible, boolean windowVisible, boolean active) {
        return attached && viewVisible && windowVisible && active;
    }

    public void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        syncLoop();
    }

    /** Resolves effective reduce-motion state (explicit override takes precedence over host). */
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

    private void rebuildGeometry(int w, int h) {
        float fw = w;
        float fh = h;
        float density = getResources().getDisplayMetrics().density;
        float minDim = Math.min(fw, fh);
        showBar = (minDim / Math.max(density, 1f)) >= 28f;

        // Reserve bottom 14% for the subtle cinema sweep bar when size allows.
        float markBox = showBar ? minDim * 0.82f : minDim * 0.94f;
        float ox = (fw - markBox) * 0.5f;
        float oy = showBar ? (fh - markBox) * 0.32f : (fh - markBox) * 0.5f;
        float s = markBox / 100f;

        kPath.reset();
        kPath.moveTo(ox + K_POINTS[0] * s, oy + K_POINTS[1] * s);
        for (int i = 2; i < K_POINTS.length; i += 2) {
            kPath.lineTo(ox + K_POINTS[i] * s, oy + K_POINTS[i + 1] * s);
        }
        kPath.close();

        dotCx = ox + DOT_CX_NORM * s;
        dotCy = oy + DOT_CY_NORM * s;
        dotRadius = Math.max(2f, DOT_R_NORM * s);

        // 22-degree diagonal specular cinema light beam across K
        float band = markBox * 0.26f;
        sheenGradient =
                new LinearGradient(
                        -band,
                        oy,
                        band,
                        oy + markBox * 0.42f,
                        new int[] {0x00FFFFFF, 0xCCFFFFFF, 0x55FF3B30, 0x00FFFFFF},
                        new float[] {0f, 0.48f, 0.72f, 1f},
                        Shader.TileMode.CLAMP);
        sheenPaint.setShader(sheenGradient);

        // Bottom hairline progress bar geometry
        barWidth = markBox * 0.78f;
        barLeft = (fw - barWidth) * 0.5f;
        float barH = Math.max(2f, minDim * 0.055f);
        float barTop = Math.min(fh - barH - 1f, oy + markBox * 0.92f);
        barRadius = barH * 0.5f;
        barTrackRect.set(barLeft, barTop, barLeft + barWidth, barTop + barH);

        float segW = barWidth * 0.46f;
        barGradient =
                new LinearGradient(
                        0f,
                        barTop,
                        segW,
                        barTop,
                        new int[] {0x00FF3B30, 0xFFFF3B30, 0xFFFFFFFF},
                        new float[] {0f, 0.58f, 1f},
                        Shader.TileMode.CLAMP);
        barSweepPaint.setShader(barGradient);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = getResources().getDisplayMetrics().density;
        int defaultPx = Math.max(1, Math.round(46f * density));
        int w = resolveSize(defaultPx, widthMeasureSpec);
        int h = resolveSize(defaultPx, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            rebuildGeometry(w, h);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean reducedNow = isReducedMotionEffective();
        float alpha = computeRibbonAlpha(phase, reducedNow);
        float sheenProgress = computeSheenProgress(phase, reducedNow);

        // 1) Base crisp A1 optical-balance K
        kPaint.setAlpha(Math.round(255f * 0.86f * alpha));
        canvas.drawPath(kPath, kPaint);

        // 2) Diagonal Aperture Sweep light beam masked strictly to K path
        if (sheenProgress >= 0f && sheenProgress <= 1f && sheenGradient != null) {
            float sweepX = (-0.30f + 1.65f * sheenProgress) * w;
            sheenMatrix.setTranslate(sweepX, 0f);
            sheenGradient.setLocalMatrix(sheenMatrix);
            sheenPaint.setAlpha(Math.round(255f * alpha));
            canvas.drawPath(kPath, sheenPaint);
        }

        // 3) Upper-right cinema tally red dot (#FF3B30) with calm pulse
        float dotPulse =
                reducedNow
                        ? 1f
                        : (0.56f + 0.44f * (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * phase)));
        dotPaint.setAlpha(Math.round(255f * dotPulse * alpha));
        canvas.drawCircle(dotCx, dotCy, dotRadius, dotPaint);

        // 4) Hairline red-to-white sliding progress bar
        if (showBar && barGradient != null) {
            barTrackPaint.setAlpha(Math.round(36f * alpha));
            canvas.drawRoundRect(barTrackRect, barRadius, barRadius, barTrackPaint);

            float segW = barWidth * 0.46f;
            float slideT = reducedNow ? 0.35f : easeInOutCubic(phase);
            float fillLeft = barLeft - segW * 0.4f + (barWidth + segW * 0.4f) * slideT;
            float clampedL = Math.max(barLeft, fillLeft);
            float clampedR = Math.min(barLeft + barWidth, fillLeft + segW);
            if (clampedR > clampedL) {
                barMatrix.setTranslate(fillLeft, 0f);
                barGradient.setLocalMatrix(barMatrix);
                barFillRect.set(clampedL, barTrackRect.top, clampedR, barTrackRect.bottom);
                barSweepPaint.setAlpha(Math.round(255f * alpha));
                canvas.drawRoundRect(barFillRect, barRadius, barRadius, barSweepPaint);
            }
        }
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
