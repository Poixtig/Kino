// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.TextClock
import com.poixtig.kino.core.KinoAppHost

/** Lightweight TV page materials. Android draws these without sampling the video or window. */
internal object TvPageSurface {
    const val INK = TvDesignTokens.TEXT_ON_FOCUS
    private val STATES = arrayOf(
        intArrayOf(android.R.attr.state_focused),
        intArrayOf(android.R.attr.state_pressed),
        intArrayOf(android.R.attr.state_selected),
        intArrayOf(),
    )

    @JvmStatic
    fun gradient(a: KinoAppHost, radius: Int, top: Int, bottom: Int, rim: Int): GradientDrawable =
        gradient(a, radius, top, bottom, rim, 1f)

    @JvmStatic
    fun gradient(
        a: KinoAppHost,
        radius: Int,
        top: Int,
        bottom: Int,
        rim: Int,
        strokeDp: Float,
    ): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
            cornerRadius = a.dpPx(radius.toFloat()).toFloat()
            if (rim != 0) setStroke(maxOf(1, a.dpPx(strokeDp)), rim)
        }

    @JvmStatic
    fun applyBackdrop(a: KinoAppHost, root: View, mode: Int) {
        if ((mode != Prefs.BG_MODE_ADAPTIVE && mode != Prefs.BG_MODE_GRADIENT) ||
            a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        ) {
            root.setBackgroundColor(TvDesignTokens.BG_CANVAS)
            return
        }
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(TvDesignTokens.BG_ELEVATED, 0xFF0C0E14.toInt(), TvDesignTokens.BG_CANVAS),
        )
    }

    @JvmStatic
    fun panel(a: KinoAppHost): Drawable {
        val opaque = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        return gradient(
            a,
            TvDesignTokens.RADIUS_PILL_DP,
            if (opaque) TvDesignTokens.GLASS_MINIMAL_TOP else TvDesignTokens.GLASS_PANEL_CINEMA_TOP,
            if (opaque) TvDesignTokens.GLASS_MINIMAL_BOTTOM else TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM,
            TvDesignTokens.STROKE_HAIRLINE,
            1f,
        )
    }

    @JvmStatic
    fun controls(a: KinoAppHost, radius: Int, bare: Boolean): Drawable =
        StateListDrawable().apply {
            addState(
                STATES[0],
                gradient(
                    a,
                    radius,
                    TvDesignTokens.FOCUS_GRADIENT_TOP,
                    TvDesignTokens.FOCUS_GRADIENT_BOTTOM,
                    TvDesignTokens.FOCUS_RIM_WHITE,
                    2f,
                ),
            )
            addState(
                STATES[1],
                gradient(
                    a,
                    radius,
                    TvDesignTokens.FOCUS_HALO,
                    0xFFE4E7EE.toInt(),
                    TvDesignTokens.FOCUS_RIM_WHITE,
                    1.5f,
                ),
            )
            addState(
                STATES[2],
                gradient(
                    a,
                    radius,
                    if (bare) 0x26FFFFFF else TvDesignTokens.SURFACE_GLASS_HIGH,
                    if (bare) 0x1AFFFFFF else TvDesignTokens.SURFACE_GLASS_MID,
                    TvDesignTokens.STROKE_STRONG,
                    1.2f,
                ),
            )
            addState(
                STATES[3],
                gradient(
                    a,
                    radius,
                    if (bare) 0 else TvDesignTokens.SURFACE_GLASS_LOW,
                    if (bare) 0 else TvDesignTokens.SURFACE_GLASS_LOW,
                    if (bare) 0 else TvDesignTokens.STROKE_HAIRLINE,
                    1f,
                ),
            )
        }

    @JvmStatic
    fun button(a: KinoAppHost, b: Button, radius: Int) {
        b.elevation = 0f
        b.background = controls(a, radius, false)
        b.setTextColor(
            ColorStateList(
                STATES,
                intArrayOf(INK, INK, TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_PRIMARY),
            ),
        )
        b.onFocusChangeListener = null
    }

    @JvmStatic
    fun clock(a: KinoAppHost): TextClock = TextClock(a.asActivity()).apply {
        format12Hour = "HH:mm"
        format24Hour = "HH:mm"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dpPx(16f).toFloat())
        setTextColor(TvDesignTokens.TEXT_SECONDARY)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        TvDesignTokens.applyTabularNums(this)
    }
}
