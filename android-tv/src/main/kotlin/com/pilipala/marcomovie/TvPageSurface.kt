// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.TextClock

/** Lightweight TV page materials. Android draws these without sampling the video or window. */
internal object TvPageSurface {
    const val INK = 0xff151822.toInt()
    private val STATES = arrayOf(
        intArrayOf(android.R.attr.state_focused),
        intArrayOf(android.R.attr.state_pressed),
        intArrayOf(android.R.attr.state_selected),
        intArrayOf(),
    )

    @JvmStatic
    fun gradient(a: MainActivity, radius: Int, top: Int, bottom: Int, rim: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
            cornerRadius = a.dp(radius.toFloat()).toFloat()
            if (rim != 0) setStroke(maxOf(1, a.dp(0.7f)), rim)
        }

    @JvmStatic
    fun applyBackdrop(a: MainActivity, root: View, mode: Int) {
        if ((mode != Prefs.BG_MODE_ADAPTIVE && mode != Prefs.BG_MODE_GRADIENT) ||
            a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        ) {
            root.setBackgroundColor(0xff0d0f14.toInt())
            return
        }
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff171b24.toInt(), 0xff10131a.toInt(), 0xff0b0d12.toInt()),
        )
    }

    @JvmStatic
    fun panel(a: MainActivity): Drawable {
        val opaque = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        return gradient(
            a,
            22,
            if (opaque) 0xff1e232e.toInt() else 0xe4191e28.toInt(),
            if (opaque) 0xff161a24.toInt() else 0xe812161f.toInt(),
            0x24ffffff,
        )
    }

    @JvmStatic
    fun controls(a: MainActivity, radius: Int, bare: Boolean): Drawable =
        StateListDrawable().apply {
            addState(STATES[0], gradient(a, radius, 0xffffffff.toInt(), 0xffdae1eb.toInt(), 0xfff8fbff.toInt()))
            addState(STATES[1], gradient(a, radius, 0xffedf2f9.toInt(), 0xffcfd7e3.toInt(), 0))
            addState(
                STATES[2],
                gradient(
                    a,
                    radius,
                    if (bare) 0x2cffffff else 0xff2b384d.toInt(),
                    if (bare) 0x1cffffff else 0xff202a3b.toInt(),
                    0x38ffffff,
                ),
            )
            addState(
                STATES[3],
                gradient(
                    a,
                    radius,
                    if (bare) 0 else 0xff252b38.toInt(),
                    if (bare) 0 else 0xff1c212c.toInt(),
                    if (bare) 0 else 0x22ffffff,
                ),
            )
        }

    @JvmStatic
    fun button(a: MainActivity, b: Button, radius: Int) {
        b.background = controls(a, radius, false)
        b.setTextColor(
            ColorStateList(
                STATES,
                intArrayOf(INK, INK, 0xffe6fff6.toInt(), 0xfff0f2f7.toInt()),
            ),
        )
        b.onFocusChangeListener = null
    }

    @JvmStatic
    fun clock(a: MainActivity): TextClock = TextClock(a).apply {
        format12Hour = "HH:mm"
        format24Hour = "HH:mm"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(16f).toFloat())
        setTextColor(0xffbfc5d3.toInt())
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }
}
