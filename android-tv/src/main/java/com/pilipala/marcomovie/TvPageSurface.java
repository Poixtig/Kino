package com.pilipala.marcomovie;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.TextClock;

/** Lightweight TV page materials. Android draws these without sampling the video or window. */
final class TvPageSurface {
    static final int INK = 0xff151822;
    private static final int[][] STATES = {
        {android.R.attr.state_focused}, {android.R.attr.state_pressed},
        {android.R.attr.state_selected}, {}
    };

    private TvPageSurface() {}

    static GradientDrawable gradient(MainActivity a, int radius, int top, int bottom, int rim) {
        GradientDrawable d =
                new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {top, bottom});
        d.setCornerRadius(a.dp(radius));
        if (rim != 0) d.setStroke(Math.max(1, a.dp(0.7f)), rim);
        return d;
    }

    static void applyBackdrop(MainActivity a, android.view.View root, int mode) {
        if ((mode != Prefs.BG_MODE_ADAPTIVE && mode != Prefs.BG_MODE_GRADIENT)
                || a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)) {
            root.setBackgroundColor(0xff0d0f14);
            return;
        }
        root.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        new int[] {0xff171b24, 0xff10131a, 0xff0b0d12}));
    }

    static Drawable panel(MainActivity a) {
        boolean opaque = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        return gradient(
                a,
                22,
                opaque ? 0xff1e232e : 0xe4191e28,
                opaque ? 0xff161a24 : 0xe812161f,
                0x24ffffff);
    }

    static Drawable controls(MainActivity a, int radius, boolean bare) {
        StateListDrawable d = new StateListDrawable();
        d.addState(STATES[0], gradient(a, radius, 0xffffffff, 0xffdae1eb, 0xfff8fbff));
        d.addState(STATES[1], gradient(a, radius, 0xffedf2f9, 0xffcfd7e3, 0));
        d.addState(
                STATES[2],
                gradient(
                        a,
                        radius,
                        bare ? 0x2cffffff : 0xff2b384d,
                        bare ? 0x1cffffff : 0xff202a3b,
                        0x38ffffff));
        d.addState(
                STATES[3],
                gradient(
                        a,
                        radius,
                        bare ? 0 : 0xff252b38,
                        bare ? 0 : 0xff1c212c,
                        bare ? 0 : 0x22ffffff));
        return d;
    }

    static void button(MainActivity a, Button b, int radius) {
        b.setBackground(controls(a, radius, false));
        b.setTextColor(new ColorStateList(STATES, new int[] {INK, INK, 0xffe6fff6, 0xfff0f2f7}));
        b.setOnFocusChangeListener(null);
    }

    static TextClock clock(MainActivity a) {
        TextClock c = new TextClock(a);
        c.setFormat12Hour("HH:mm");
        c.setFormat24Hour("HH:mm");
        c.setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(16));
        c.setTextColor(0xffbfc5d3);
        c.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.setIncludeFontPadding(false);
        return c;
    }
}
