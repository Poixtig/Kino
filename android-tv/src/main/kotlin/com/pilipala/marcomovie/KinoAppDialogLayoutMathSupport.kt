// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

internal object KinoAppDialogLayoutMathSupport {
    @JvmStatic
    fun computeMaxContentHeight(winH: Int, chromeH: Int, outerMarginY: Int, minH: Int): Int {
        val budget = maxOf(0, winH - maxOf(0, outerMarginY))
        return maxOf(0, budget - maxOf(0, chromeH))
    }

    @JvmStatic
    fun computeDialogWindowBounds(
        visibleW: Int,
        visibleH: Int,
        preferredMaxW: Int,
        defaultMarginH: Int,
        defaultOuterMarginY: Int,
        defaultPadH: Int,
    ): AppDialog.DialogWindowBounds {
        val safeVisW = maxOf(1, visibleW)
        val safeVisH = maxOf(1, visibleH)
        val marginH = minOf(maxOf(0, defaultMarginH), maxOf(0, safeVisW / 12))
        val availW = maxOf(1, safeVisW - marginH)
        val width = maxOf(1, minOf(maxOf(1, preferredMaxW), availW))
        val padH = minOf(maxOf(0, defaultPadH), maxOf(0, width / 10))
        val innerW = maxOf(1, width - padH * 2)
        val outerMarginY = minOf(maxOf(0, defaultOuterMarginY), maxOf(0, safeVisH / 10))
        val maxH = maxOf(1, safeVisH - outerMarginY)
        return AppDialog.DialogWindowBounds(width, maxH, innerW, padH, outerMarginY)
    }

    @JvmStatic
    fun computeFooterColumns(
        innerWidthPx: Int,
        maxButtonNeededPx: Int,
        gapPx: Int,
        buttonCount: Int,
    ): Int {
        val count = maxOf(1, buttonCount)
        val need = maxOf(1, maxButtonNeededPx)
        val gap = maxOf(0, gapPx)
        if (count <= 1) return 1
        if (count * need + (count - 1) * gap <= innerWidthPx) return count
        if (count >= 2 && (2 * need + gap) <= innerWidthPx) return 2
        return 1
    }
}
