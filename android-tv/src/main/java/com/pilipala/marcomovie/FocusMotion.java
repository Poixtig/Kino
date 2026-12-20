package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

/** Shared frame clock and velocity-preserving focus/press springs. No layout animation. */
final class FocusMotion {
    static final float TV_SPRING_FREQ = 17.5f;
    static final float TV_SPRING_THRESH = 0.002f;
    static final long RAPID_KEY_REPEAT_WINDOW_MS = 160L;
    private static volatile long lastRapidKeyRepeatMs = 0L;

    static void noteRapidKeyRepeat() {
        lastRapidKeyRepeatMs = android.os.SystemClock.uptimeMillis();
    }

    static boolean shouldDowngradeForKeyRepeat(long nowMs, long lastRepeatMs) {
        if (lastRepeatMs <= 0L) return false;
        long delta = nowMs - lastRepeatMs;
        return delta >= 0L && delta < RAPID_KEY_REPEAT_WINDOW_MS;
    }

    static boolean isRapidKeyRepeatActive() {
        return shouldDowngradeForKeyRepeat(
                android.os.SystemClock.uptimeMillis(), lastRapidKeyRepeatMs);
    }

    private static final long BOUNDARY_NUDGE_COOLDOWN_MS = 220L;
    private static long lastBoundaryNudgeMs;
    private static int lastBoundaryViewHash;

    static boolean isDpadDirectionKey(int keyCode) {
        return KinoFocusMotionPolicySupport.isDpadDirectionKey(keyCode);
    }

    static boolean isBoundaryFeedbackEligible(MainActivity a, View focused) {
        return KinoFocusMotionPolicySupport.isBoundaryFeedbackEligible(a, focused);
    }

    static View findScrollableAncestor(View view) {
        return KinoFocusMotionPolicySupport.findScrollableAncestor(view);
    }

    private static DecelerateInterpolator tvDecelCache;
    private static android.view.animation.Interpolator tvSpringCurveCache;

    static void applyZeroShadowOutline(View view) {
        KinoFocusMotionPolicySupport.applyZeroShadowOutline(view);
    }

    interface ProgressCallback {
        void apply(float progress);
    }

    static final class SpringHandle {
        final MainActivity a;
        final View view;
        final MotionSpring spring = new MotionSpring(0f, TV_SPRING_FREQ, TV_SPRING_THRESH);
        final float scaleGain;
        final ProgressCallback callback;
        MotionLoop.Step animator;
        boolean focused;

        SpringHandle(MainActivity a, View view, float scaleGain, ProgressCallback callback) {
            this.a = a;
            this.view = view;
            this.scaleGain = Math.max(1f, scaleGain);
            this.callback = callback;
            UiCompat.setDefaultFocusHighlightEnabled(view, false);
            if (a != null && a.isTvDevice()) {
                applyZeroShadowOutline(view);
            }
            view.addOnAttachStateChangeListener(
                    new View.OnAttachStateChangeListener() {
                        @Override
                        public void onViewAttachedToWindow(View v) {
                            unclipAncestors(v);
                        }

                        @Override
                        public void onViewDetachedFromWindow(View v) {
                            stop();
                            spring.snap(focused ? 1f : 0f);
                            applyFrame();
                        }
                    });
            applyFrame();
        }

        void stop() {
            if (animator != null) {
                MotionLoop.remove(animator);
                animator = null;
            }
        }

        void setFocused(boolean nextFocused) {
            focused = nextFocused;
            spring.target(nextFocused ? 1f : 0f);
            if (nextFocused) unclipAncestors(view);
            boolean reduced = isReducedMotion(a);
            if (reduced || isRapidKeyRepeatActive() || !view.isAttachedToWindow()) {
                stop();
                spring.snap(spring.target);
                applyFrame();
                return;
            }
            if (animator == null && spring.step(0f)) {
                animator =
                        seconds -> {
                            if (!view.isAttachedToWindow()) {
                                animator = null;
                                return false;
                            }
                            if (isReducedMotion(a)) {
                                spring.snap(spring.target);
                                applyFrame();
                                animator = null;
                                return false;
                            }
                            boolean moving = spring.step(seconds);
                            applyFrame();
                            if (!moving) animator = null;
                            return moving;
                        };
                MotionLoop.add(animator);
            } else {
                applyFrame();
            }
        }

        void refresh() {
            applyFrame();
        }

        private void applyFrame() {
            float p = Math.max(0f, Math.min(1f, spring.value));
            boolean reduced = isReducedMotion(a);
            float scale = reduced ? 1f : (1f + (scaleGain - 1f) * p);
            if (view.getScaleX() != scale) view.setScaleX(scale);
            if (view.getScaleY() != scale) view.setScaleY(scale);
            if (a != null) {
                float tz = (!reduced && scaleGain > 1.001f) ? p * a.dp(2) : 0f;
                if (view.getTranslationZ() != tz) view.setTranslationZ(tz);
            }
            if (callback != null) {
                callback.apply(p);
            }
        }
    }

    static SpringHandle bindCustomSpring(
            MainActivity a, View view, float scaleGain, ProgressCallback callback) {
        return new SpringHandle(a, view, scaleGain, callback);
    }

    private static DecelerateInterpolator tvDecel() {
        if (tvDecelCache == null) tvDecelCache = new DecelerateInterpolator();
        return tvDecelCache;
    }

    static android.view.animation.Interpolator tvSpringCurve() {
        if (tvSpringCurveCache == null) {
            tvSpringCurveCache =
                    android.os.Build.VERSION.SDK_INT >= 21
                            ? new android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
                            : tvDecel();
        }
        return tvSpringCurveCache;
    }

    static final class State {
        final GradientDrawable background = new GradientDrawable();
        final MotionSpring emphasis = new MotionSpring(0, TV_SPRING_FREQ, TV_SPRING_THRESH),
                compression = new MotionSpring(0, 36f, .0025f);
        MotionLoop.Step animator;
        int targetColor, color, stroke, text, normal, active, idleText, activeText, radiusPx;
        int appliedRadiusPx = -1, strokeWidthPx = -1;
        float scale = 1, elevation, gain = 1;
        boolean ready, pressed, border, unclipped, tvMode;
    }

    static int lerpColor(int start, int end, float fraction) {
        return KinoFocusMotionPolicySupport.lerpColor(start, end, fraction);
    }

    static boolean hasDirectScrollChild(ViewGroup g) {
        return KinoFocusMotionPolicySupport.hasDirectScrollChild(g);
    }

    static void unclipAncestors(View view) {
        KinoFocusMotionPolicySupport.unclipAncestors(view);
    }

    static State state(View view) {
        UiCompat.setDefaultFocusHighlightEnabled(view, false);
        State state = (State) view.getTag(R.id.focus_motion);
        if (state == null) {
            state = new State();
            view.setTag(R.id.focus_motion, state);
            final State saved = state;
            view.addOnAttachStateChangeListener(
                    new View.OnAttachStateChangeListener() {
                        public void onViewAttachedToWindow(View v) {
                            unclipAncestors(v);
                            saved.unclipped = true;
                        }

                        public void onViewDetachedFromWindow(View v) {
                            cancel(saved);
                            v.animate().cancel();
                            saved.pressed = false;
                            saved.unclipped = false;
                            saved.compression.snap(0);
                            v.setAlpha(1);
                        }
                    });
        }
        return state;
    }

    static void cancel(State state) {
        if (state.animator != null) {
            MotionLoop.remove(state.animator);
            state.animator = null;
        }
    }

    static void style(
            MainActivity a,
            View view,
            boolean focused,
            int normal,
            int active,
            int radius,
            int idleText,
            int activeText,
            boolean border,
            float gain) {
        State state = state(view);
        if (!state.unclipped) {
            unclipAncestors(view);
            if (view.isAttachedToWindow()) state.unclipped = true;
        }
        if (state.strokeWidthPx < 0)
            state.strokeWidthPx =
                    Math.max(1, Math.round(view.getResources().getDisplayMetrics().density * 2));
        if (!state.ready) {
            state.ready = true;
            state.color = normal;
            state.text = idleText;
            state.stroke = 0x00f5f5f7;
            state.background.setColor(normal);
            state.background.setStroke(state.strokeWidthPx, state.stroke);
            view.animate().cancel();
        }
        state.targetColor = focused ? active : normal;
        state.normal = normal;
        state.active = active;
        state.idleText = idleText;
        state.activeText = activeText;
        state.border = border;
        state.gain = gain;
        state.tvMode = a != null && a.isTvDevice();
        if (state.tvMode) applyZeroShadowOutline(view);
        state.radiusPx =
                a != null
                        ? a.dp(radius)
                        : Math.round(radius * view.getResources().getDisplayMetrics().density);
        if (state.appliedRadiusPx != state.radiusPx && view.getWidth() == 0) {
            state.appliedRadiusPx = state.radiusPx;
            state.background.setCornerRadius(state.radiusPx);
        }
        if (view.getBackground() != state.background) view.setBackground(state.background);
        if (!focused) {
            state.pressed = false;
            state.compression.target(0);
        }
        state.emphasis.target(focused ? 1 : 0);
        transition(a, view, state);
    }

    static boolean isReducedMotion(MainActivity a) {
        return a != null
                && (a.reduced || (a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED, false)));
    }

    static float resolveScale(float gain, float emphasis, float compression, boolean reduced) {
        return KinoFocusMotionPolicySupport.resolveScale(gain, emphasis, compression, reduced);
    }

    static int resolveStrokeColor(boolean border, float emphasis, boolean reduced) {
        return KinoFocusMotionPolicySupport.resolveStrokeColor(border, emphasis, reduced);
    }

    static void transition(MainActivity a, View view, State state) {
        boolean reduced = isReducedMotion(a);
        if (a != null && a.isTvDevice()) {
            state.tvMode = true;
            applyZeroShadowOutline(view);
        }
        if (reduced || (!state.pressed && isRapidKeyRepeatActive()) || !view.isAttachedToWindow()) {
            cancel(state);
            view.animate().cancel();
            state.emphasis.snap(state.emphasis.target);
            state.compression.snap(state.compression.target);
            paint(a, view, state, reduced);
            return;
        }
        if (!state.emphasis.step(0) && !state.compression.step(0)) {
            paint(a, view, state, false);
            return;
        }
        if (state.animator != null) return;
        state.animator =
                seconds -> {
                    if (!view.isAttachedToWindow()) {
                        state.animator = null;
                        return false;
                    }
                    if (isReducedMotion(a)) {
                        state.emphasis.snap(state.emphasis.target);
                        state.compression.snap(state.compression.target);
                        paint(a, view, state, true);
                        state.animator = null;
                        return false;
                    }
                    boolean moving = state.emphasis.step(seconds);
                    moving |= state.compression.step(seconds);
                    paint(a, view, state, false);
                    if (!moving) state.animator = null;
                    return moving;
                };
        MotionLoop.add(state.animator);
    }

    static void paint(View view, State state, boolean reduced) {
        paint(null, view, state, reduced);
    }

    static void paint(MainActivity a, View view, State state, boolean reduced) {
        float f = Math.max(0, Math.min(1, state.emphasis.value)),
                p = Math.max(0, Math.min(1, state.compression.value));
        int color = lerpColor(state.normal, state.active, f);
        int outline = resolveStrokeColor(state.border, f, reduced);
        int activeResolved =
                KinoFocusMotionPolicySupport.resolveActiveTextColor(
                        view, state.active, state.activeText);
        int text =
                reduced
                        ? (f < .5f ? state.idleText : activeResolved)
                        : lerpColor(state.idleText, activeResolved, f);
        float effectiveGain =
                KinoFocusMotionPolicySupport.resolveEffectiveGain(a, view, state.gain);
        if (a != null) {
            applyZeroShadowOutline(view);
            float tz = (!reduced && effectiveGain > 1.001f) ? f * a.dp(2) : 0f;
            if (view.getTranslationZ() != tz) view.setTranslationZ(tz);
        }
        apply(
                view,
                state,
                color,
                outline,
                text,
                resolveScale(effectiveGain, f, p, reduced),
                0,
                1 - .1f * p);
    }

    static void apply(
            View view,
            State state,
            int color,
            int stroke,
            int text,
            float scale,
            float elevation,
            float alpha) {
        if (state.color != color) {
            state.background.setColor(color);
            state.color = color;
        }
        int maxRadius =
                view.getWidth() > 0 && view.getHeight() > 0
                        ? Math.min(view.getWidth(), view.getHeight()) / 2
                        : state.radiusPx;
        int effectiveRadius = Math.min(state.radiusPx, maxRadius);
        if (state.stroke != stroke) {
            int newAlpha = Color.alpha(stroke);
            int oldAlpha = Color.alpha(state.stroke);
            boolean endpoint =
                    newAlpha == 0
                            || stroke == MotionTokens.TV_FOCUS_STROKE_ARGB
                            || Math.abs(newAlpha - oldAlpha) >= 8;
            if (endpoint) {
                int sw =
                        state.strokeWidthPx > 0
                                ? state.strokeWidthPx
                                : Math.max(
                                        1,
                                        Math.round(
                                                view.getResources().getDisplayMetrics().density
                                                        * 2));
                state.background.setStroke(sw, stroke);
                state.stroke = stroke;
            }
        }
        if (state.appliedRadiusPx != effectiveRadius) {
            state.background.setCornerRadius(effectiveRadius);
            state.appliedRadiusPx = effectiveRadius;
        }
        if (view instanceof TextView && ((TextView) view).getCurrentTextColor() != text)
            ((TextView) view).setTextColor(text);
        if (view.getScaleX() != scale) view.setScaleX(scale);
        if (view.getScaleY() != scale) view.setScaleY(scale);
        if (view.getElevation() != elevation) view.setElevation(elevation);
        if (view.getAlpha() != alpha) view.setAlpha(alpha);
        state.text = text;
        state.scale = scale;
        state.elevation = elevation;
    }

    static void press(MainActivity a, View view, boolean pressed) {
        State state = (State) view.getTag(R.id.focus_motion);
        if (state == null || state.pressed == pressed) return;
        state.pressed = pressed;
        state.compression.target(pressed ? 1 : 0);
        transition(a, view, state);
    }

    static void key(MainActivity a, View view, int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)
            press(a, view, event.getAction() == KeyEvent.ACTION_DOWN);
    }

    /**
     * Tactile 5.5dp Apple TV-style damped boundary nudge + muted boundary audio cue when D-pad hits
     * a navigation edge, preventing the "frozen remote" perception.
     */
    static void nudgeBoundary(MainActivity a, View view, int keyCode) {
        if (!isBoundaryFeedbackEligible(a, view)) return;
        TvFocusSound.onBoundaryHit(a);
        if (isReducedMotion(a)) return;
        long now = android.os.SystemClock.uptimeMillis();
        int hash = System.identityHashCode(view);
        if (hash == lastBoundaryViewHash && now - lastBoundaryNudgeMs < BOUNDARY_NUDGE_COOLDOWN_MS) {
            return;
        }
        lastBoundaryViewHash = hash;
        lastBoundaryNudgeMs = now;
        float d = a.dp(5.5f);
        float dx = 0f;
        float dy = 0f;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) dx = -d;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) dx = d;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) dy = -d;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) dy = d;
        else return;

        view.animate().cancel();
        view.animate()
                .translationX(dx)
                .translationY(dy)
                .setDuration(65L)
                .setInterpolator(tvDecel())
                .withEndAction(
                        () -> {
                            if (view.isAttachedToWindow()) {
                                view.animate()
                                        .translationX(0f)
                                        .translationY(0f)
                                        .setDuration(135L)
                                        .setInterpolator(tvSpringCurve())
                                        .start();
                            } else {
                                view.setTranslationX(0f);
                                view.setTranslationY(0f);
                            }
                        })
                .start();
    }
}
