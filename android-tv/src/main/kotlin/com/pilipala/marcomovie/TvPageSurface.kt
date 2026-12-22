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
    const val INK = 0xff16161a.toInt()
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
            root.setBackgroundColor(0xff0e0e11.toInt())
            return
        }
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff16161a.toInt(), 0xff16161a.toInt(), 0xff0e0e11.toInt()),
        )
    }

    @JvmStatic
    fun panel(a: MainActivity): Drawable {
        val opaque = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        return gradient(
            a,
            22,
            if (opaque) 0xff1e1e22.toInt() else 0xe41e1e22.toInt(),
            if (opaque) 0xff16161a.toInt() else 0xe816161a.toInt(),
            0x24ffffff,
        )
    }

    @JvmStatic
    fun controls(a: MainActivity, radius: Int, bare: Boolean): Drawable =
        StateListDrawable().apply {
            addState(STATES[0], gradient(a, radius, 0xffffffff.toInt(), 0xffe2e2e5.toInt(), 0xfffbfbfe.toInt()))
            addState(STATES[1], gradient(a, radius, 0xfff2f2f5.toInt(), 0xffd8d8db.toInt(), 0))
            addState(
                STATES[2],
                gradient(
                    a,
                    radius,
                    if (bare) 0x2cffffff else 0xff1e1e22.toInt(),
                    if (bare) 0x1cffffff else 0xff1e1e22.toInt(),
                    0x38ffffff,
                ),
            )
            addState(
                STATES[3],
                gradient(
                    a,
                    radius,
                    if (bare) 0 else 0xff1e1e22.toInt(),
                    if (bare) 0 else 0xff1e1e22.toInt(),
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
                intArrayOf(INK, INK, 0xfff3f3f6.toInt(), 0xfff3f3f6.toInt()),
            ),
        )
        b.onFocusChangeListener = null
    }

    @JvmStatic
    fun clock(a: MainActivity): TextClock = TextClock(a).apply {
        format12Hour = "HH:mm"
        format24Hour = "HH:mm"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(16f).toFloat())
        setTextColor(0xffc7c7ca.toInt())
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }
}
