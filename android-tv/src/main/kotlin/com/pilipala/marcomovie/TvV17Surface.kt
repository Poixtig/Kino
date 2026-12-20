// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View

/** Lightweight tinted surfaces; no video capture, blur, or output-surface replacement. */
internal object TvV17Surface {
    @JvmStatic
    fun rounded(color: Int, radiusPx: Float, strokeColor: Int, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** Mutates an existing GradientDrawable in place to avoid per-focus-move allocations on TV. */
    @JvmStatic
    fun applyRounded(view: View?, color: Int, radiusPx: Float, strokeColor: Int, strokePx: Int) {
        if (view == null) return
        val bg = view.background
        if (bg is GradientDrawable) {
            bg.setColor(color)
            bg.cornerRadius = radiusPx
            bg.setStroke(maxOf(0, strokePx), if (strokePx > 0) strokeColor else 0)
            return
        }
        view.background = rounded(color, radiusPx, strokeColor, strokePx)
    }

    @JvmStatic
    fun panel(theme: TvV17Theme, radiusPx: Float): GradientDrawable = rounded(
        if (theme.reducedTransparency) TvV17Theme.OPAQUE_SURFACE else TvV17Theme.SURFACE,
        radiusPx,
        0x1affffff,
        1,
    )

    /** L2 elevated card surface with optional subtle hairline edge. */
    @JvmStatic
    fun cardSurface(theme: TvV17Theme?, radiusPx: Float): GradientDrawable {
        val opaque = theme != null && theme.reducedTransparency
        return rounded(
            if (opaque) TvV17Theme.OPAQUE_SURFACE else TvV17Theme.SURFACE_CARD,
            radiusPx,
            0x14ffffff,
            1,
        )
    }

    /** L1 subtle resting pill surface. */
    @JvmStatic
    fun restPill(radiusPx: Float): GradientDrawable =
        rounded(TvV17Theme.REST_SURFACE, radiusPx, TvV17Theme.REST_STROKE, 1)

    /** L2 selected-but-unfocused pill so active tabs/options stay distinct from focused items. */
    @JvmStatic
    fun selectedUnfocusedPill(radiusPx: Float): GradientDrawable =
        rounded(TvV17Theme.SELECTED_UNFOCUSED, radiusPx, TvV17Theme.SELECTED_UNFOCUSED_STROKE, 1)

    /** L3 soft-pearl active focus pill. */
    @JvmStatic
    fun focusPill(radiusPx: Float): GradientDrawable = rounded(TvV17Theme.FOCUS, radiusPx, 0, 0)

    @JvmStatic
    fun liquidPanel(a: MainActivity, radiusPx: Float): Drawable =
        TvGlassTier.createLiquidPanel(a, radiusPx, TvGlassTier.currentTier(a))

    /** Static frosted tint: no blur passes, video readback or continuous repaint. */
    @JvmStatic
    @JvmOverloads
    fun navigationEdge(theme: TvV17Theme, expanded: Boolean = false): GradientDrawable {
        if (theme.reducedTransparency) {
            return GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xff161c26.toInt(), 0xff161c26.toInt(), 0xff161c26.toInt(), 0x00161c26),
            )
        }
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (expanded) {
                intArrayOf(0xf40d1017.toInt(), 0xde0d1017.toInt(), 0x990d1017.toInt(), 0x000d1017)
            } else {
                intArrayOf(0x880d1017.toInt(), 0x380d1017, 0x000d1017)
            },
        )
    }
}
