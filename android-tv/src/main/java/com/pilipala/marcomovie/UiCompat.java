package com.pilipala.marcomovie;

import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.LruCache;
import android.util.StateSet;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;

/** Runtime UI helpers (minSdkVersion = 23). */
final class UiCompat {
    private UiCompat() {}

    static boolean equals(Object a, Object b) {
        return a == b || (a != null && a.equals(b));
    }

    static boolean isAttached(View view) {
        return view != null && view.isAttachedToWindow();
    }

    static boolean isLaidOut(View view) {
        return view != null && view.isLaidOut();
    }

    static void setBackground(View view, Drawable drawable) {
        if (view != null) {
            view.setBackground(drawable);
        }
    }

    static void setClipToOutline(View view, boolean clipToOutline) {
        if (view != null) {
            view.setClipToOutline(clipToOutline);
        }
    }

    static boolean supportsDefaultFocusHighlightApi(int sdkInt) {
        return sdkInt >= 26;
    }

    /**
     * Disables Android API 26+ automatic {@code defaultFocusHighlight} (the translucent gray
     * RippleDrawable drawn in {@code View.draw()} after {@code dispatchDraw()}) on views that
     * either should stay visually pure (such as the full-screen player root) or draw their own
     * custom focus highlight.
     */
    static void setDefaultFocusHighlightEnabled(View view, boolean enabled) {
        if (view != null && supportsDefaultFocusHighlightApi(Build.VERSION.SDK_INT)) {
            view.setDefaultFocusHighlightEnabled(enabled);
        }
    }

    /**
     * Builds an explicit focus-stateful solid color background ({@code state_focused} + default) so
     * {@code Drawable#hasFocusStateSpecified()} is {@code true} even on OEM TV ROMs that ignore
     * {@code defaultFocusHighlightEnabled}.
     */
    static Drawable createFocusSafeColorBackground(int color) {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(color));
        bg.addState(StateSet.WILD_CARD, new ColorDrawable(color));
        return bg;
    }

    static void setElevation(View view, float elevation) {
        if (view != null && view.getElevation() != elevation) {
            view.setElevation(elevation);
        }
    }

    static float safeShadowRadius(int sdkInt, float radius) {
        if (sdkInt <= 23 || Float.isNaN(radius) || radius <= 0f) {
            return 0f;
        }
        return Math.min(radius, 25f);
    }

    /**
     * Guards against API <= 23 RenderScript {@code ScriptIntrinsicBlur} crashes on {@code TextView}
     * shadow radii and clamps modern hardware-accelerated radii to the 25px RS limit.
     */
    static void setShadowLayer(TextView view, float radius, float dx, float dy, int color) {
        if (view == null) return;
        float safe = safeShadowRadius(Build.VERSION.SDK_INT, radius);
        if (safe <= 0f) {
            view.setShadowLayer(0f, 0f, 0f, 0);
        } else {
            view.setShadowLayer(safe, dx, dy, color);
        }
    }

    static int generateViewId() {
        return View.generateViewId();
    }

    static void setShowSoftInputOnFocus(EditText input, boolean show) {
        if (input != null) {
            input.setShowSoftInputOnFocus(show);
        }
    }

    static void tintSeekBar(SeekBar bar, int progressColor, int thumbColor) {
        if (bar != null) {
            bar.setProgressTintList(ColorStateList.valueOf(progressColor));
            bar.setThumbTintList(ColorStateList.valueOf(thumbColor));
        }
    }

    static void postOnAnimation(View view, Runnable action) {
        if (view != null && action != null) {
            view.postOnAnimation(action);
        }
    }

    static void startWithEndAction(
            ViewPropertyAnimator animator, View hostView, long durationMs, Runnable endAction) {
        if (animator != null) {
            animator.withEndAction(endAction).start();
        }
    }

    static void setLayerPaint(View view, Paint paint) {
        if (view != null) {
            view.setLayerPaint(paint);
        }
    }

    static <K, V> void trimCache(LruCache<K, V> cache, int maxSize) {
        if (cache != null) {
            cache.trimToSize(maxSize);
        }
    }
}
