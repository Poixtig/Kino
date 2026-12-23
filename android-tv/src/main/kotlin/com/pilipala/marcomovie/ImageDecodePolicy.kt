// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoImageBudget

/** Decode enough pixels for the displayed artwork while bounding TV memory. */
internal object ImageDecodePolicy {
    @JvmStatic
    fun sample(
        width: Int,
        height: Int,
        boxWidth: Int,
        boxHeight: Int,
        crop: Boolean,
        detail: Boolean,
    ): Int = KinoImageBudget.computeSampleSize(width, height, boxWidth, boxHeight, crop, detail)

    @JvmStatic
    fun targetWidth(viewWidth: Int, detail: Boolean): Int =
        maxOf(1, minOf(if (detail) 1920 else 480, if (viewWidth > 64) viewWidth else if (detail) 1280 else 320))

    @JvmStatic
    fun targetHeight(viewHeight: Int, detail: Boolean): Int =
        maxOf(1, minOf(if (detail) 1620 else 720, if (viewHeight > 64) viewHeight else if (detail) 1080 else 480))

    @JvmStatic
    fun cacheKey(address: String?, width: Int, height: Int, crop: Boolean, detail: Boolean): String =
        "$address|${width}x$height|${if (crop) "crop" else "fit"}${if (detail) "|detail" else ""}"

    @JvmStatic
    fun cacheBytes(memoryClassMb: Int): Int = KinoImageBudget.computeCacheBytes(memoryClassMb)

    @JvmStatic
    fun sampleTransparent(width: Int, height: Int, maxW: Int, maxH: Int): Int {
        if (width <= 0 || height <= 0) return 1
        val boundW = if (maxW > 0) maxW else 960
        val boundH = if (maxH > 0) maxH else 320
        var sample = 1
        while (sample <= 16384 &&
            width / (sample * 2) >= boundW &&
            height / (sample * 2) >= boundH
        ) {
            sample *= 2
        }
        return sample
    }
}
